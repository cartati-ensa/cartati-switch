package com.cartati.switching.fraud;

import com.cartati.switching.journal.TransactionJournalEntry;
import com.cartati.switching.journal.TransactionStatus;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/**
 * CFL-75 : le score de risque. Chaque indice est explicable et ajoute des points ; c'est leur cumul qui refuse
 * un paiement, pas un achat inhabituel isolé. Calcul pur, sans base ni horloge : tout est donné en paramètre.
 */
final class RiskScorer {

    /** Moins de paiements que cela : les habitudes de la carte ne sont pas connues. */
    static final int KNOWN_CARD_PAYMENTS = 5;
    /** En dessous de 1 000 MAD, un montant n'est jamais « gros ». */
    static final long BIG_AMOUNT_CENTS = 100_000;
    /** Jusqu'à 20 MAD : le montant typique d'un essai de carte volée. */
    static final long TEST_AMOUNT_CENTS = 2_000;

    private static final ZoneId MOROCCO = ZoneId.of("Africa/Casablanca");
    private static final Set<TransactionStatus> ACCEPTED =
            Set.of(TransactionStatus.AUTORISEE, TransactionStatus.CAPTUREE, TransactionStatus.REMBOURSEE);

    /** Le score et les indices qui l'expliquent, par exemple « REFUS_REPETES:60 NUIT:20 ». */
    record Risk(int score, List<String> signals) {
        String explanation() {
            return String.join(" ", signals);
        }
    }

    private final FraudProperties.Score rules;

    RiskScorer(FraudProperties.Score rules) {
        this.rules = rules;
    }

    /**
     * @param history              paiements précédents de la même carte, sans le paiement en cours
     * @param cardsRefusedAtMerchant cartes différentes refusées récemment chez ce commerçant
     */
    Risk score(long amount, String merchantId, List<TransactionJournalEntry> history,
               long cardsRefusedAtMerchant, Instant now) {
        Instant recent = now.minus(rules.getRecent());
        List<String> signals = new ArrayList<>();
        int score = 0;

        int refusals = (int) recentOnes(history, recent).filter(this::refusedByBank).count();
        score += add(signals, "REFUS_REPETES", refusals * rules.getRefusalPoints());

        List<TransactionJournalEntry> accepted =
                history.stream().filter(entry -> ACCEPTED.contains(entry.getStatus())).toList();
        double average = accepted.stream().mapToLong(TransactionJournalEntry::getAmount).average().orElse(0);
        boolean big = amount >= BIG_AMOUNT_CENTS;
        if (big && accepted.size() >= KNOWN_CARD_PAYMENTS && amount >= average * rules.getUnusualAmountFactor()) {
            score += add(signals, "MONTANT_INHABITUEL", rules.getUnusualAmountPoints());
        }
        if (big && recentOnes(accepted, recent).anyMatch(entry -> entry.getAmount() <= TEST_AMOUNT_CENTS)) {
            score += add(signals, "PETIT_PUIS_GROS", rules.getTestThenBigPoints());
        }

        long otherMerchants = recentOnes(history, recent).map(TransactionJournalEntry::getMerchantId)
                .filter(Objects::nonNull).filter(other -> !other.equals(merchantId)).distinct().count();
        if (otherMerchants >= rules.getMerchants()) {
            score += add(signals, "COMMERCANTS_MULTIPLES", rules.getMerchantsPoints());
        }
        if (cardsRefusedAtMerchant >= rules.getRefusedCards()) {
            score += add(signals, "CARTES_EN_SERIE", rules.getRefusedCardsPoints());
        }

        int hour = now.atZone(MOROCCO).getHour();
        if (hour >= 1 && hour < 5) {
            score += add(signals, "NUIT", rules.getNightPoints());
        }
        return new Risk(score, signals);
    }

    /**
     * Seuls les refus de la banque comptent. Une panne n'accuse pas le client, et compter nos propres refus
     * bloquerait une carte sans fin. La banque répond aussi SUSPICION_FRAUDE pour un CVV faux : celui-là compte.
     */
    private boolean refusedByBank(TransactionJournalEntry entry) {
        return entry.getStatus() == TransactionStatus.REFUSEE
                && entry.getIssuerService() != null
                && !"BANQUE_INDISPONIBLE".equals(entry.getDeclineCode())
                && (entry.getRiskScore() == null || entry.getRiskScore() < rules.getThreshold());
    }

    private static Stream<TransactionJournalEntry> recentOnes(List<TransactionJournalEntry> entries, Instant since) {
        return entries.stream().filter(entry -> entry.getReceivedAt().isAfter(since));
    }

    private static int add(List<String> signals, String name, int points) {
        if (points > 0) {
            signals.add(name + ":" + points);
        }
        return points;
    }
}
