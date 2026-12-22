package com.cartati.switching.settlement;

import com.cartati.switching.journal.TransactionJournalEntry;
import com.cartati.switching.journal.TransactionJournalRepository;
import com.cartati.switching.journal.TransactionJournalService;
import com.cartati.switching.journal.TransactionStatus;
import com.cartati.switching.routing.AcquirerAuthorizationRequest;
import com.cartati.switching.routing.AcquirerAuthorizationRequest.CardData;
import com.cartati.switching.routing.AcquirerAuthorizationRequest.MerchantData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** CFL-61 : ce que le journal conserve pour le fichier de compensation. */
@DataJpaTest
@Import(TransactionJournalService.class)
class SettlementMovementTest {

    private static final Instant AUTHORIZED_AT = Instant.parse("2026-12-14T10:15:31Z");
    private static final Instant CAPTURED_AT = Instant.parse("2026-12-14T18:02:10Z");
    private static final Instant REFUNDED_AT = Instant.parse("2026-12-14T20:30:00Z");

    @Autowired private TransactionJournalService journalService;
    @Autowired private TransactionJournalRepository journalRepository;
    @Autowired private SettlementMovementRepository movementRepository;

    private UUID transactionId;

    @BeforeEach
    void authorizedPayment() {
        transactionId = UUID.randomUUID();
        journalService.recordRequest(new AcquirerAuthorizationRequest(
                transactionId, 12550L, "MAD", "ECOMMERCE",
                new CardData("4970101234567890", 9, 2028, "123"),
                new MerchantData("M-0001", "Boutique Démo", "WEB-01", "5411", "MA"),
                Instant.parse("2026-12-14T10:15:30Z")), "issuer-service");
        journalService.recordResponse(transactionId, TransactionStatus.AUTORISEE, null, "A1B2C3", AUTHORIZED_AT);
    }

    private List<SettlementMovement> movements() {
        return movementRepository.findByTransactionIdOrderById(transactionId);
    }

    @Test
    void authorizationAloneCreatesNoMovement() {
        assertTrue(movements().isEmpty());
    }

    @Test
    void partialCaptureKeepsCapturedAmountAndAuthorizationDate() {
        journalService.recordCapture(transactionId, TransactionStatus.CAPTUREE, 10000L, CAPTURED_AT);

        assertEquals(1, movements().size());
        SettlementMovement capture = movements().get(0);
        assertEquals(MovementType.CAPTURE, capture.getMovementType());
        assertEquals(10000L, capture.getAmount());
        assertNull(capture.getRefundId());
        assertEquals(TransactionStatus.CAPTUREE, capture.getTransactionStatus());
        assertEquals(CAPTURED_AT, capture.getMovementAt());

        TransactionJournalEntry entry = journalRepository.findByTransactionId(transactionId).orElseThrow();
        assertEquals(TransactionStatus.CAPTUREE, entry.getStatus());
        assertEquals(12550L, entry.getAmount());
        assertEquals("A1B2C3", entry.getAuthorizationCode());
        assertEquals(AUTHORIZED_AT, entry.getAuthorizedAt());
        assertEquals(CAPTURED_AT, entry.getRespondedAt());
    }

    @Test
    void captureSentTwiceIsCountedOnce() {
        journalService.recordCapture(transactionId, TransactionStatus.CAPTUREE, 12550L, CAPTURED_AT);
        journalService.recordCapture(transactionId, TransactionStatus.CAPTUREE, 12550L, CAPTURED_AT);

        assertEquals(1, movements().size());
    }

    @Test
    void twoRefundsAreTwoMovementsWithTheirOwnAmount() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        journalService.recordCapture(transactionId, TransactionStatus.CAPTUREE, 12550L, CAPTURED_AT);
        journalService.recordRefund(transactionId, first, TransactionStatus.CAPTUREE, 5000L, REFUNDED_AT);
        journalService.recordRefund(transactionId, second, TransactionStatus.REMBOURSEE, 7550L,
                REFUNDED_AT.plusSeconds(60));
        // Le premier remboursement est renvoyé après coup : ni nouveau mouvement, ni retour en arrière.
        journalService.recordRefund(transactionId, first, TransactionStatus.CAPTUREE, 5000L, REFUNDED_AT);

        List<SettlementMovement> all = movements();
        assertEquals(3, all.size());
        assertEquals(first, all.get(1).getRefundId());
        assertEquals(5000L, all.get(1).getAmount());
        assertEquals(TransactionStatus.CAPTUREE, all.get(1).getTransactionStatus());
        assertEquals(second, all.get(2).getRefundId());
        assertEquals(7550L, all.get(2).getAmount());
        assertEquals(TransactionStatus.REMBOURSEE, all.get(2).getTransactionStatus());

        TransactionJournalEntry entry = journalRepository.findByTransactionId(transactionId).orElseThrow();
        assertEquals(TransactionStatus.REMBOURSEE, entry.getStatus());
        assertEquals(AUTHORIZED_AT, entry.getAuthorizedAt());
    }

    @Test
    void movementRequiresPositiveAmountAndRefundId() {
        assertThrows(IllegalArgumentException.class, () -> SettlementMovement.capture(
                transactionId, 0L, TransactionStatus.CAPTUREE, CAPTURED_AT));
        assertThrows(IllegalArgumentException.class, () -> SettlementMovement.refund(
                transactionId, null, 5000L, TransactionStatus.CAPTUREE, REFUNDED_AT));
    }
}
