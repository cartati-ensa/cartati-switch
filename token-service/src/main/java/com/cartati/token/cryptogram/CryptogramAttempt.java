package com.cartati.token.cryptogram;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** CFL-45 : chaque présentation d'un cryptogramme : par qui, quand, et avec quel résultat. */
@Entity
@Table(name = "cryptogram_attempt")
public class CryptogramAttempt {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "cryptogram_hash", nullable = false, updatable = false, length = 64)
    private String cryptogramHash;

    @Column(name = "transaction_id", nullable = false, updatable = false)
    private UUID transactionId;

    @Column(name = "merchant_id", nullable = false, updatable = false, length = 32)
    private String merchantId;

    @Column(name = "terminal_id", updatable = false, length = 32)
    private String terminalId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 20)
    private CryptogramResult result;

    @Column(name = "attempted_at", nullable = false, updatable = false)
    private Instant attemptedAt;

    protected CryptogramAttempt() {
    }

    public CryptogramAttempt(String cryptogramHash, UUID transactionId, String merchantId, String terminalId,
                             CryptogramResult result, Instant attemptedAt) {
        this.cryptogramHash = cryptogramHash;
        this.transactionId = transactionId;
        this.merchantId = merchantId;
        this.terminalId = terminalId;
        this.result = result;
        this.attemptedAt = attemptedAt;
    }

    public String getCryptogramHash() { return cryptogramHash; }
    public UUID getTransactionId() { return transactionId; }
    public String getMerchantId() { return merchantId; }
    public String getTerminalId() { return terminalId; }
    public CryptogramResult getResult() { return result; }
    public Instant getAttemptedAt() { return attemptedAt; }
}
