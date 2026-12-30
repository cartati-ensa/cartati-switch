package com.cartati.switching.notification;

import com.cartati.switching.journal.TransactionJournalService;
import com.cartati.switching.journal.TransactionStatus;
import com.cartati.switching.routing.AcquirerAuthorizationRequest;
import com.cartati.switching.routing.AcquirerAuthorizationRequest.CardData;
import com.cartati.switching.routing.AcquirerAuthorizationRequest.MerchantData;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CFL-30 : ce que le journal annonce au porteur, et ce qu'il n'annonce pas. */
@DataJpaTest
@Import(TransactionJournalService.class)
@RecordApplicationEvents
class JournalNotificationTest {

    private static final Instant NOW = Instant.parse("2026-12-30T10:15:31Z");

    @Autowired
    private TransactionJournalService journal;
    @Autowired
    private ApplicationEvents events;

    private UUID payment(String issuer) {
        UUID id = UUID.randomUUID();
        journal.recordRequest(new AcquirerAuthorizationRequest(id, 12550L, "MAD", "ECOMMERCE",
                new CardData("4970101234567890", 9, 2028, "123"),
                new MerchantData("M-0001", "Boutique Démo", "WEB-01", "5411", "MA"), NOW), issuer);
        return id;
    }

    private List<PaymentEvent> sent() {
        return events.stream(PaymentEvent.class).toList();
    }

    @Test
    void announcesTheDecisionOnceButNotTheWaitForTheCode() {
        UUID id = payment("issuer-service");
        journal.recordResponse(id, TransactionStatus.EN_ATTENTE, null, null, NOW, NOW.plusSeconds(300));
        assertTrue(sent().isEmpty());

        journal.recordResponse(id, TransactionStatus.AUTORISEE, null, "A1B2C3", NOW);
        journal.recordResponse(id, TransactionStatus.AUTORISEE, null, "A1B2C3", NOW); // lecture d'état
        journal.recordCapture(id, TransactionStatus.CAPTUREE, 12550, NOW);

        assertEquals(1, sent().size());
        PaymentEvent event = sent().getFirst();
        assertEquals(PaymentEvent.Type.AUTORISEE, event.type());
        assertEquals(id + ":AUTORISEE", event.eventId());
        assertEquals(12550, event.amount());
    }

    @Test
    void announcesAPartialRefundOnceEvenIfItIsSentAgain() {
        UUID id = payment("issuer-service");
        UUID refundId = UUID.randomUUID();
        journal.recordResponse(id, TransactionStatus.AUTORISEE, null, "A1B2C3", NOW);
        journal.recordCapture(id, TransactionStatus.CAPTUREE, 12550, NOW);
        journal.recordRefund(id, refundId, TransactionStatus.CAPTUREE, 5000, NOW);
        journal.recordRefund(id, refundId, TransactionStatus.CAPTUREE, 5000, NOW);

        assertEquals(List.of(PaymentEvent.Type.AUTORISEE, PaymentEvent.Type.REMBOURSEMENT),
                sent().stream().map(PaymentEvent::type).toList());
        assertEquals(5000, sent().getLast().amount());
        assertEquals("MAD", sent().getLast().currency());
    }

    @Test
    void announcesARefusalWithItsReasonUnlessNoBankIsConcerned() {
        UUID refused = payment("issuer-service");
        UUID unknownBin = payment(null);
        journal.recordResponse(refused, TransactionStatus.REFUSEE, "SOLDE_INSUFFISANT", null, NOW);
        journal.recordResponse(unknownBin, TransactionStatus.REFUSEE, "BANQUE_INDISPONIBLE", null, NOW);

        assertEquals(1, sent().size());
        assertEquals("SOLDE_INSUFFISANT", sent().getFirst().declineCode());
    }
}
