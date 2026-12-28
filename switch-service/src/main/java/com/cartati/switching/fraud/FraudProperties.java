package com.cartati.switching.fraud;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.List;

/**
 * CFL-44 : seuils de l'anti-fraude, modifiables dans application.yml. Un seuil absurde (zéro, liste vide)
 * bloquerait tous les paiements : le service refuse alors de démarrer.
 */
@Component
@Validated
@ConfigurationProperties(prefix = "cartati.switch.fraud")
public class FraudProperties {

    /** Nombre de paiements acceptés par carte pendant {@link #window} ; le suivant est refusé. */
    @Positive
    private int maxPayments = 10;

    @NotNull
    private Duration window = Duration.ofSeconds(60);

    /** Montant maximum d'un paiement, en centimes (inclus). */
    @Positive
    private long maxAmountCents = 2_000_000;

    /** Pays de commerçant acceptés (ISO 3166-1 alpha-2). */
    @NotEmpty
    private List<String> allowedCountries = List.of("MA");

    /** CFL-75 : le score. Mettre les points d'un indice à zéro le désactive. */
    @Valid
    @NotNull
    private Score score = new Score();

    public Score getScore() { return score; }
    public void setScore(Score score) { this.score = score; }
    public int getMaxPayments() { return maxPayments; }
    public void setMaxPayments(int maxPayments) { this.maxPayments = maxPayments; }
    public Duration getWindow() { return window; }
    public void setWindow(Duration window) { this.window = window; }
    public long getMaxAmountCents() { return maxAmountCents; }
    public void setMaxAmountCents(long maxAmountCents) { this.maxAmountCents = maxAmountCents; }
    public List<String> getAllowedCountries() { return allowedCountries; }
    public void setAllowedCountries(List<String> allowedCountries) { this.allowedCountries = allowedCountries; }

    public static class Score {

        /** Score à partir duquel le paiement est refusé. */
        @Positive
        private int threshold = 100;
        /** « Récemment » : refus répétés, petit paiement d'essai, commerçants différents. */
        @NotNull
        private Duration recent = Duration.ofMinutes(10);
        /** Période qui sert à connaître les habitudes de la carte. */
        @NotNull
        private Duration history = Duration.ofDays(30);
        /** Par paiement récent de la carte refusé par la banque : 5 refus suffisent. */
        @PositiveOrZero
        private int refusalPoints = 20;
        /** Montant inhabituel : autant de fois la moyenne de la carte. */
        @Positive
        private int unusualAmountFactor = 5;
        @PositiveOrZero
        private int unusualAmountPoints = 40;
        /** Paiement minuscule, puis gros montant : la carte volée a été essayée. */
        @PositiveOrZero
        private int testThenBigPoints = 40;
        /** Autres commerçants récents à partir desquels la carte circule trop vite. */
        @Positive
        private int merchants = 3;
        @PositiveOrZero
        private int merchantsPoints = 40;
        /** Cartes différentes refusées récemment chez un même commerçant : essais de numéros en série. */
        @Positive
        private int refusedCards = 6;
        @PositiveOrZero
        private int refusedCardsPoints = 60;
        /** Entre 1 h et 5 h au Maroc. */
        @PositiveOrZero
        private int nightPoints = 20;

        public int getThreshold() { return threshold; }
        public void setThreshold(int threshold) { this.threshold = threshold; }
        public Duration getRecent() { return recent; }
        public void setRecent(Duration recent) { this.recent = recent; }
        public Duration getHistory() { return history; }
        public void setHistory(Duration history) { this.history = history; }
        public int getRefusalPoints() { return refusalPoints; }
        public void setRefusalPoints(int refusalPoints) { this.refusalPoints = refusalPoints; }
        public int getUnusualAmountFactor() { return unusualAmountFactor; }
        public void setUnusualAmountFactor(int unusualAmountFactor) { this.unusualAmountFactor = unusualAmountFactor; }
        public int getUnusualAmountPoints() { return unusualAmountPoints; }
        public void setUnusualAmountPoints(int unusualAmountPoints) { this.unusualAmountPoints = unusualAmountPoints; }
        public int getTestThenBigPoints() { return testThenBigPoints; }
        public void setTestThenBigPoints(int testThenBigPoints) { this.testThenBigPoints = testThenBigPoints; }
        public int getMerchants() { return merchants; }
        public void setMerchants(int merchants) { this.merchants = merchants; }
        public int getMerchantsPoints() { return merchantsPoints; }
        public void setMerchantsPoints(int merchantsPoints) { this.merchantsPoints = merchantsPoints; }
        public int getRefusedCards() { return refusedCards; }
        public void setRefusedCards(int refusedCards) { this.refusedCards = refusedCards; }
        public int getRefusedCardsPoints() { return refusedCardsPoints; }
        public void setRefusedCardsPoints(int refusedCardsPoints) { this.refusedCardsPoints = refusedCardsPoints; }
        public int getNightPoints() { return nightPoints; }
        public void setNightPoints(int nightPoints) { this.nightPoints = nightPoints; }
    }
}
