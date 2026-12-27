package com.cartati.switching.fraud;

import com.cartati.switching.journal.TransactionJournalEntry;
import com.cartati.switching.journal.TransactionJournalRepository;
import com.cartati.switching.journal.TransactionStatus;
import com.cartati.switching.routing.AcquirerAuthorizationRequest;
import com.cartati.switching.routing.AcquirerAuthorizationRequest.CardData;
import com.cartati.switching.routing.AcquirerAuthorizationRequest.MerchantData;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** CFL-44 : chaque règle au seuil exact, puis juste au-dessus, avec le vrai comptage en base. */
@DataJpaTest
class FraudDetectionServiceTest {

    private static final String PAN = "4000001234567899";
    private static final String MASKED_PAN = "400000******7899";

    @Autowired
    private TransactionJournalRepository journal;

    private final FraudProperties properties = new FraudProperties(); // seuils par défaut

    private boolean suspicious(long amount, String country) {
        return suspicious(UUID.randomUUID(), amount, country);
    }

    private boolean suspicious(UUID transactionId, long amount, String country) {
        return new FraudDetectionService(properties, journal).isSuspicious(new AcquirerAuthorizationRequest(
                transactionId, amount, "MAD", "ECOMMERCE",
                new CardData(PAN, 9, 2028, "123"),
                new MerchantData("M-0001", "Boutique", "WEB-01", "5411", country),
                Instant.now()));
    }

    private void journaled(int count, String maskedPan, Instant receivedAt) {
        for (int i = 0; i < count; i++) {
            journal.saveAndFlush(TransactionJournalEntry.newRequest(UUID.randomUUID(), 1000L, "MAD", "ECOMMERCE",
                    "400000", maskedPan, "M-0001", "WEB-01", "issuer-service", receivedAt, receivedAt));
        }
    }

    @Test
    void amount_isAcceptedUpToTheLimit() {
        assertFalse(suspicious(2_000_000L, "MA"));
        assertTrue(suspicious(2_000_001L, "MA"));
    }

    @Test
    void country_mustBeInTheList() {
        assertFalse(suspicious(1000L, "MA"));
        assertFalse(suspicious(1000L, "ma"));
        assertTrue(suspicious(1000L, "FR"));
    }

    @Test
    void missingCountry_isNotAFraud() {
        assertFalse(suspicious(1000L, null));
        assertFalse(suspicious(1000L, " "));
    }

    /** Le paiement en cours est déjà dans le journal : 10 lignes = 10e paiement, encore accepté. */
    @Test
    void frequency_theEleventhPaymentIsSuspicious() {
        journaled(10, MASKED_PAN, Instant.now());
        assertFalse(suspicious(1000L, "MA"));

        journaled(1, MASKED_PAN, Instant.now());
        assertTrue(suspicious(1000L, "MA"));
    }

    @Test
    void frequency_ignoresOldPaymentsAndOtherCards() {
        journaled(20, MASKED_PAN, Instant.now().minusSeconds(61));
        journaled(20, "400000******1111", Instant.now());

        assertFalse(suspicious(1000L, "MA"));
    }

    private TransactionJournalEntry refused(String maskedPan) {
        Instant now = Instant.now();
        TransactionJournalEntry entry = TransactionJournalEntry.newRequest(UUID.randomUUID(), 1000L, "MAD",
                "ECOMMERCE", "400000", maskedPan, "M-0001", "WEB-01", "issuer-service", now, now);
        entry.applyResponse(TransactionStatus.REFUSEE, "SOLDE_INSUFFISANT", null, now);
        return journal.saveAndFlush(entry);
    }

    /** CFL-75 : le score et ses raisons restent dans le journal, et nos propres refus ne se comptent pas. */
    @Test
    void score_isKeptInTheJournal_andOurOwnRefusalsDoNotCount() {
        for (int i = 0; i < 5; i++) {
            refused(MASKED_PAN);
        }
        UUID current = refused(MASKED_PAN).getTransactionId(); // la demande en cours est déjà journalisée

        assertTrue(suspicious(current, 1000L, "MA"));

        TransactionJournalEntry entry = journal.findByTransactionId(current).orElseThrow();
        assertTrue(entry.getRiskScore() >= 100);
        assertTrue(entry.getRiskSignals().contains("REFUS_REPETES:100"));

        // Ce refus vient de nous : la carte a toujours 5 refus de la banque, pas 6
        UUID next = refused(MASKED_PAN).getTransactionId();
        suspicious(next, 1000L, "MA");
        assertTrue(journal.findByTransactionId(next).orElseThrow().getRiskSignals().contains("REFUS_REPETES:100"));
    }

    /** CFL-75 : seules les cartes différentes comptent, pas les essais d'une même carte. */
    @Test
    void refusedCards_areCountedOncePerCard() {
        refused("400000******0001");
        refused("400000******0001");
        refused("400000******0002");

        assertEquals(2, journal.countCardsRefusedAt("M-0001", Instant.now().minusSeconds(60), 100));
    }
}
