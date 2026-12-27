package com.cartati.switching.fraud;

import com.cartati.switching.journal.TransactionJournalEntry;
import com.cartati.switching.journal.TransactionStatus;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CFL-75 : un indice isolé laisse passer le paiement, leur cumul le refuse. */
class RiskScorerTest {

    /** Midi en UTC : jamais la nuit au Maroc. */
    private static final Instant NOON = Instant.parse("2026-12-14T12:00:00Z");
    private static final String SHOP = "M-0001";

    private final RiskScorer scorer = new RiskScorer(new FraudProperties.Score());
    private final List<TransactionJournalEntry> history = new ArrayList<>();

    private void past(int count, long amount, String merchant, TransactionStatus status, String code, Duration age) {
        for (int i = 0; i < count; i++) {
            Instant at = NOON.minus(age);
            TransactionJournalEntry entry = TransactionJournalEntry.newRequest(UUID.randomUUID(), amount, "MAD",
                    "ECOMMERCE", "400000", "400000******7899", merchant, "WEB-01", "issuer-service", at, at);
            entry.applyResponse(status, code, null, at);
            history.add(entry);
        }
    }

    private RiskScorer.Risk score(long amount) {
        return scorer.score(amount, SHOP, history, 0, NOON);
    }

    @Test
    void firstPaymentOfACardIsNotSuspicious() {
        assertEquals(0, score(1_900_000).score());
    }

    @Test
    void usualPaymentIsNotSuspicious() {
        past(10, 30_000, SHOP, TransactionStatus.CAPTUREE, null, Duration.ofDays(3));
        assertEquals(0, score(45_000).score());
    }

    @Test
    void unusualAmountAloneIsNotEnough() {
        past(5, 30_000, SHOP, TransactionStatus.CAPTUREE, null, Duration.ofDays(3));
        assertEquals(0, score(149_999).score());

        RiskScorer.Risk risk = score(150_000);
        assertEquals(40, risk.score());
        assertEquals(List.of("MONTANT_INHABITUEL:40"), risk.signals());
    }

    @Test
    void fourPaymentsAreNotAHabitYet() {
        past(4, 10_000, SHOP, TransactionStatus.CAPTUREE, null, Duration.ofDays(3));
        assertEquals(0, score(500_000).score());
    }

    /** Carte volée essayée : la banque refuse le CVV avec SUSPICION_FRAUDE, au cinquième refus la carte est arrêtée. */
    @Test
    void repeatedRefusalsAddUpUntilTheCardIsStopped() {
        past(4, 10_000, SHOP, TransactionStatus.REFUSEE, "SUSPICION_FRAUDE", Duration.ofMinutes(2));
        assertEquals(80, score(10_000).score());

        past(1, 10_000, SHOP, TransactionStatus.REFUSEE, "SOLDE_INSUFFISANT", Duration.ofMinutes(1));
        assertEquals(100, score(10_000).score());
    }

    @Test
    void outagesAndOldRefusalsAreNotTheCustomersFault() {
        past(9, 10_000, SHOP, TransactionStatus.REFUSEE, "BANQUE_INDISPONIBLE", Duration.ofMinutes(1));
        past(9, 10_000, SHOP, TransactionStatus.REFUSEE, "SOLDE_INSUFFISANT", Duration.ofMinutes(11));
        assertEquals(0, score(10_000).score());
    }

    @Test
    void severalWeakSignalsRefuseThePayment() {
        past(5, 20_000, SHOP, TransactionStatus.CAPTUREE, null, Duration.ofDays(2));
        past(1, 1_000, SHOP, TransactionStatus.AUTORISEE, null, Duration.ofMinutes(5));
        past(1, 1_000, SHOP, TransactionStatus.REFUSEE, "OTP_INVALIDE", Duration.ofMinutes(4));

        RiskScorer.Risk risk = score(500_000);

        assertEquals(100, risk.score());
        assertEquals("REFUS_REPETES:20 MONTANT_INHABITUEL:40 PETIT_PUIS_GROS:40", risk.explanation());
    }

    @Test
    void cardMovingBetweenMerchantsTooFast() {
        past(1, 10_000, "M-2", TransactionStatus.CAPTUREE, null, Duration.ofMinutes(3));
        past(1, 10_000, "M-3", TransactionStatus.CAPTUREE, null, Duration.ofMinutes(2));
        assertEquals(0, score(10_000).score());

        past(1, 10_000, "M-4", TransactionStatus.CAPTUREE, null, Duration.ofMinutes(1));
        assertEquals(40, score(10_000).score());
    }

    @Test
    void manyCardsRefusedAtTheSameMerchant() {
        assertEquals(0, scorer.score(10_000, SHOP, history, 5, NOON).score());
        assertEquals(60, scorer.score(10_000, SHOP, history, 6, NOON).score());
    }

    @Test
    void nightAloneNeverRefuses() {
        RiskScorer.Risk risk = scorer.score(10_000, SHOP, history, 0, Instant.parse("2026-12-14T02:30:00Z"));
        assertEquals(List.of("NUIT:20"), risk.signals());
        assertTrue(risk.score() < new FraudProperties.Score().getThreshold());
    }
}
