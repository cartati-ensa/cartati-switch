package com.cartati.switching.fraud;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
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

    public int getMaxPayments() { return maxPayments; }
    public void setMaxPayments(int maxPayments) { this.maxPayments = maxPayments; }
    public Duration getWindow() { return window; }
    public void setWindow(Duration window) { this.window = window; }
    public long getMaxAmountCents() { return maxAmountCents; }
    public void setMaxAmountCents(long maxAmountCents) { this.maxAmountCents = maxAmountCents; }
    public List<String> getAllowedCountries() { return allowedCountries; }
    public void setAllowedCountries(List<String> allowedCountries) { this.allowedCountries = allowedCountries; }
}
