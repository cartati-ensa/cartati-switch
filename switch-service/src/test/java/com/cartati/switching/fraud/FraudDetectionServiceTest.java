package com.cartati.switching.fraud;

import com.cartati.switching.journal.TransactionJournalEntry;
import com.cartati.switching.journal.TransactionJournalRepository;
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
        return new FraudDetectionService(properties, journal).isSuspicious(new AcquirerAuthorizationRequest(
                UUID.randomUUID(), amount, "MAD", "ECOMMERCE",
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
}
