package com.cartati.switching.journal;

import com.cartati.switching.routing.AcquirerAuthorizationRequest;
import com.cartati.switching.routing.AcquirerAuthorizationRequest.CardData;
import com.cartati.switching.routing.AcquirerAuthorizationRequest.MerchantData;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest
@Import(TransactionJournalService.class)
class TransactionJournalServiceTest {

    private static final String PAN = "4970101234567890";
    private static final String CVV = "123";

    @Autowired
    private TransactionJournalService journalService;

    @Autowired
    private TransactionJournalRepository repository;

    private AcquirerAuthorizationRequest request(UUID transactionId) {
        return new AcquirerAuthorizationRequest(
                transactionId,
                12550L,
                "MAD",
                "ECOMMERCE",
                new CardData(PAN, 9, 2028, CVV),
                new MerchantData("M-0001", "Boutique Démo", "WEB-01", "5411", "MA"),
                Instant.parse("2026-12-14T10:15:30Z")
        );
    }

    @Test
    void recordRequest_createsPendingEntryWithBinAndMaskedPan() {
        UUID id = UUID.randomUUID();

        journalService.recordRequest(request(id), "issuer-service");

        TransactionJournalEntry entry = repository.findByTransactionId(id).orElseThrow();
        assertEquals(TransactionStatus.EN_ATTENTE, entry.getStatus());
        assertEquals(12550L, entry.getAmount());
        assertEquals("MAD", entry.getCurrency());
        assertEquals("497010", entry.getBin());
        assertEquals("497010******7890", entry.getMaskedPan());
        assertEquals("M-0001", entry.getMerchantId());
        assertEquals("issuer-service", entry.getIssuerService());
        assertNotNull(entry.getReceivedAt());
        assertNull(entry.getRespondedAt());
    }

    /** CFL-74 : seules les annulations non confirmées par la banque sont à relancer. */
    @Test
    void pendingReversals_listsOnlyUnconfirmedCancellations() {
        UUID lost = UUID.randomUUID();
        UUID normal = UUID.randomUUID();
        journalService.recordRequest(request(lost), "issuer-service");
        journalService.recordRequest(request(normal), "issuer-service");

        journalService.setReversalPending(lost, true);
        assertTrue(isPending(lost));
        assertFalse(isPending(normal));

        journalService.setReversalPending(lost, false);
        assertFalse(isPending(lost));
    }

    private boolean isPending(UUID transactionId) {
        return journalService.pendingReversals().stream()
                .anyMatch(entry -> entry.getTransactionId().equals(transactionId));
    }

    @Test
    void recordResponse_updatesStatusAndAuthorizationCode() {
        UUID id = UUID.randomUUID();
        journalService.recordRequest(request(id), "issuer-service");
        Instant respondedAt = Instant.parse("2026-12-14T10:15:31Z");

        journalService.recordResponse(id, TransactionStatus.AUTORISEE, null, "A1B2C3", respondedAt);

        TransactionJournalEntry entry = repository.findByTransactionId(id).orElseThrow();
        assertEquals(TransactionStatus.AUTORISEE, entry.getStatus());
        assertEquals("A1B2C3", entry.getAuthorizationCode());
        assertEquals(respondedAt, entry.getRespondedAt());
    }

    @Test
    void recordResponse_keepsDeclineCodeWhenRefused() {
        UUID id = UUID.randomUUID();
        journalService.recordRequest(request(id), "issuer-service");

        journalService.recordResponse(id, TransactionStatus.REFUSEE, "SOLDE_INSUFFISANT", null, Instant.now());

        TransactionJournalEntry entry = repository.findByTransactionId(id).orElseThrow();
        assertEquals(TransactionStatus.REFUSEE, entry.getStatus());
        assertEquals("SOLDE_INSUFFISANT", entry.getDeclineCode());
    }

    @Test
    void neverStoresFullPanOrCvv() throws IllegalAccessException {
        UUID id = UUID.randomUUID();
        journalService.recordRequest(request(id), "issuer-service");

        TransactionJournalEntry entry = repository.findByTransactionId(id).orElseThrow();

        // On parcourt TOUS les champs de l'entité : aucun ne doit contenir le PAN complet ou le CVV.
        for (Field field : TransactionJournalEntry.class.getDeclaredFields()) {
            field.setAccessible(true);
            Object value = field.get(entry);
            if (value instanceof String text) {
                assertFalse(text.contains(PAN), "PAN complet trouvé dans le champ " + field.getName());
                assertNotEquals(CVV, text, "CVV trouvé dans le champ " + field.getName());
            }
        }
    }

    @Test
    void sameTransactionIdCannotBeJournaledTwice() {
        UUID id = UUID.randomUUID();
        journalService.recordRequest(request(id), "issuer-service");

        assertThrows(DataIntegrityViolationException.class,
                () -> journalService.recordRequest(request(id), "issuer-service"));
    }

    @Test
    void unknownIssuerStatusIsNeverTreatedAsAuthorized() {
        assertEquals(TransactionStatus.EN_ATTENTE, TransactionStatus.fromValue("STATUT_BIZARRE"));
        assertEquals(TransactionStatus.EN_ATTENTE, TransactionStatus.fromValue(null));
        assertEquals(TransactionStatus.AUTORISEE, TransactionStatus.fromValue("AUTORISEE"));
    }

    // ── CFL-40 : findOrRecordRequest (idempotence) ─────────────────────────────

    @Test
    void findOrRecordRequest_firstCall_createsEntry_alreadyExistsFalse() {
        UUID id = UUID.randomUUID();

        TransactionJournalService.IdempotentJournalResult result =
                journalService.findOrRecordRequest(request(id), "issuer-service");

        assertFalse(result.alreadyExists());
        assertEquals(id, result.entry().getTransactionId());
        assertEquals(1L, repository.count());
    }

    @Test
    void findOrRecordRequest_secondCall_returnsExistingEntry_noNewRow() {
        UUID id = UUID.randomUUID();
        journalService.findOrRecordRequest(request(id), "issuer-service");

        TransactionJournalService.IdempotentJournalResult duplicate =
                journalService.findOrRecordRequest(request(id), "issuer-service");

        assertTrue(duplicate.alreadyExists());
        assertEquals(id, duplicate.entry().getTransactionId());
        assertEquals(1L, repository.count());
    }

    @Test
    void findOrRecordRequest_secondCall_returnsOriginalStatus() {
        UUID id = UUID.randomUUID();
        journalService.findOrRecordRequest(request(id), "issuer-service");
        journalService.recordResponse(id, TransactionStatus.AUTORISEE, null, "A1B2C3", Instant.now());

        TransactionJournalService.IdempotentJournalResult duplicate =
                journalService.findOrRecordRequest(request(id), "issuer-service");

        assertTrue(duplicate.alreadyExists());
        assertEquals(TransactionStatus.AUTORISEE, duplicate.entry().getStatus());
        assertEquals("A1B2C3", duplicate.entry().getAuthorizationCode());
    }

    @Test
    void findOrRecordRequest_sameIdDifferentAmount_isAConflict() {
        UUID id = UUID.randomUUID();
        journalService.findOrRecordRequest(request(id), "issuer-service");
        AcquirerAuthorizationRequest other = new AcquirerAuthorizationRequest(
                id, 99900L, "MAD", "ECOMMERCE",
                new CardData(PAN, 9, 2028, CVV),
                new MerchantData("M-0001", "Boutique Démo", "WEB-01", "5411", "MA"),
                Instant.parse("2026-12-14T10:15:30Z"));

        assertThrows(IdempotencyConflictException.class,
                () -> journalService.findOrRecordRequest(other, "issuer-service"));
    }

    @Test
    void pendingOtp_expiryIsKept_thenClearedByTheFinalDecision() {
        UUID id = UUID.randomUUID();
        Instant expiresAt = Instant.parse("2026-12-14T10:20:31Z");
        journalService.findOrRecordRequest(request(id), "issuer-service");

        journalService.recordResponse(id, TransactionStatus.EN_ATTENTE, null, null, Instant.now(), expiresAt);
        assertEquals(expiresAt, repository.findByTransactionId(id).orElseThrow().getOtpExpiresAt());

        journalService.recordResponse(id, TransactionStatus.AUTORISEE, null, "A1B2C3", Instant.now());
        assertNull(repository.findByTransactionId(id).orElseThrow().getOtpExpiresAt());
    }

    /** Le fichier de compensation exige le code d'autorisation : la capture ne doit pas l'effacer. */
    @Test
    void captureAndRefund_keepTheAuthorizationCode() {
        UUID id = UUID.randomUUID();
        journalService.findOrRecordRequest(request(id), "issuer-service");
        journalService.recordResponse(id, TransactionStatus.AUTORISEE, null, "A1B2C3", Instant.now());

        journalService.recordResponse(id, TransactionStatus.CAPTUREE, null, null, Instant.now());
        assertEquals("A1B2C3", repository.findByTransactionId(id).orElseThrow().getAuthorizationCode());

        journalService.recordResponse(id, TransactionStatus.REMBOURSEE, null, null, Instant.now());
        assertEquals("A1B2C3", repository.findByTransactionId(id).orElseThrow().getAuthorizationCode());
    }
}
