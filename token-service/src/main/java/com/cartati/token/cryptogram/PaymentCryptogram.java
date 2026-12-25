package com.cartati.token.cryptogram;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** CFL-45 : un cryptogramme émis (seulement son empreinte), puis le paiement qui l'a utilisé. */
@Entity
@Table(name = "payment_cryptogram")
public class PaymentCryptogram {

    @Id
    @Column(name = "cryptogram_hash", length = 64)
    private String cryptogramHash;

    @Column(nullable = false, updatable = false, length = 64)
    private String token;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "used_at")
    private Instant usedAt;

    @Column(name = "used_by_transaction")
    private UUID usedByTransaction;

    @Column(name = "used_by_merchant", length = 32)
    private String usedByMerchant;

    @Column(name = "used_by_terminal", length = 32)
    private String usedByTerminal;

    protected PaymentCryptogram() {
    }

    public PaymentCryptogram(String cryptogramHash, String token, Instant expiresAt) {
        this.cryptogramHash = cryptogramHash;
        this.token = token;
        this.expiresAt = expiresAt;
    }

    public String getCryptogramHash() { return cryptogramHash; }
    public String getToken() { return token; }
    public Instant getUsedAt() { return usedAt; }
    public UUID getUsedByTransaction() { return usedByTransaction; }
    public String getUsedByMerchant() { return usedByMerchant; }
    public String getUsedByTerminal() { return usedByTerminal; }
}
