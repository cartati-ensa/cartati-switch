package com.cartati.switching.journal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

@Entity
// CFL-75 : l'anti-fraude relit l'historique de la carte et du commerçant à chaque paiement
@Table(name = "transaction_journal", indexes = {
        @Index(name = "idx_journal_card", columnList = "masked_pan, received_at"),
        @Index(name = "idx_journal_merchant", columnList = "merchant_id, received_at")
})
public class TransactionJournalEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "transaction_id", nullable = false, unique = true, updatable = false)
    private UUID transactionId;

    @Column(nullable = false, updatable = false)
    private long amount;

    @Column(nullable = false, length = 3, updatable = false)
    private String currency;

    @Column(length = 20, updatable = false)
    private String channel;

    @Column(length = 6, updatable = false)
    private String bin;

    @Column(name = "masked_pan", length = 19, updatable = false)
    private String maskedPan;

    @Column(name = "merchant_id", length = 32, updatable = false)
    private String merchantId;

    @Column(name = "terminal_id", length = 32, updatable = false)
    private String terminalId;

    @Column(name = "issuer_service", length = 100, updatable = false)
    private String issuerService;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private TransactionStatus status;

    @Column(name = "decline_code", length = 40)
    private String declineCode;

    @Column(name = "authorization_code", length = 6)
    private String authorizationCode;

    /** CFL-40 : échéance de l'OTP demandé par C ; non nulle seulement pendant l'attente de l'OTP. */
    @Column(name = "otp_expires_at")
    private Instant otpExpiresAt;

    @Column(name = "requested_at", updatable = false)
    private Instant requestedAt;

    @Column(name = "received_at", nullable = false, updatable = false)
    private Instant receivedAt;

    @Column(name = "responded_at")
    private Instant respondedAt;

    /**
     * CFL-61 : date de l'autorisation, demandée par le fichier de compensation. Contrairement à
     * {@code respondedAt}, elle n'est pas remplacée par la date de la capture ou du remboursement.
     */
    @Column(name = "authorized_at")
    private Instant authorizedAt;

    /** CFL-74 : la banque n'a pas confirmé l'annulation, l'argent y est peut-être encore réservé. Null = non. */
    @Column(name = "reversal_pending")
    private Boolean reversalPending;

    /** CFL-75 : score de l'anti-fraude et indices qui l'expliquent. Null : rien à signaler. */
    @Column(name = "risk_score")
    private Integer riskScore;

    @Column(name = "risk_signals", length = 200)
    private String riskSignals;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    //Protège contre deux mises à jour simultanées de la même ligne.
    @Version
    private Long version;

    protected TransactionJournalEntry() {
    }


    public static TransactionJournalEntry newRequest(
            UUID transactionId,
            long amount,
            String currency,
            String channel,
            String bin,
            String maskedPan,
            String merchantId,
            String terminalId,
            String issuerService,
            Instant requestedAt,
            Instant receivedAt
    ) {
        if (transactionId == null) {
            throw new IllegalArgumentException("transactionId obligatoire");
        }
        if (amount <= 0) {
            throw new IllegalArgumentException("Le montant doit être positif (en centimes)");
        }
        TransactionJournalEntry entry = new TransactionJournalEntry();
        entry.transactionId = transactionId;
        entry.amount = amount;
        entry.currency = currency;
        entry.channel = channel;
        entry.bin = bin;
        entry.maskedPan = maskedPan;
        entry.merchantId = merchantId;
        entry.terminalId = terminalId;
        entry.issuerService = issuerService;
        entry.requestedAt = requestedAt;
        entry.receivedAt = receivedAt;
        entry.updatedAt = receivedAt;
        entry.status = TransactionStatus.EN_ATTENTE;
        return entry;
    }


    public void applyResponse(
            TransactionStatus newStatus,
            String newDeclineCode,
            String newAuthorizationCode,
            Instant newRespondedAt
    ) {
        applyResponse(newStatus, newDeclineCode, newAuthorizationCode, newRespondedAt, null);
    }

    public void applyResponse(
            TransactionStatus newStatus,
            String newDeclineCode,
            String newAuthorizationCode,
            Instant newRespondedAt,
            Instant newOtpExpiresAt
    ) {
        if (newStatus == null) {
            throw new IllegalArgumentException("status obligatoire");
        }
        if (authorizedAt == null) {
            if (status == TransactionStatus.AUTORISEE) {
                authorizedAt = respondedAt; // paiement autorisé avant l'ajout de cette colonne
            } else if (newStatus == TransactionStatus.AUTORISEE) {
                authorizedAt = newRespondedAt;
            }
        }
        this.status = newStatus;
        this.declineCode = newDeclineCode;
        // Une capture ou un remboursement ne renvoie pas de code d'autorisation : on garde celui obtenu à
        // l'autorisation, obligatoire dans le fichier de compensation (settlement-file-format.md, champ 6).
        boolean afterAuthorization =
                newStatus == TransactionStatus.CAPTUREE || newStatus == TransactionStatus.REMBOURSEE;
        if (newAuthorizationCode != null || !afterAuthorization) {
            this.authorizationCode = newAuthorizationCode;
        }
        this.otpExpiresAt = newStatus == TransactionStatus.EN_ATTENTE ? newOtpExpiresAt : null;
        this.respondedAt = newRespondedAt;
        this.updatedAt = Instant.now();
    }

    public void setReversalPending(boolean pending) {
        this.reversalPending = pending;
    }

    public Long getId() { return id; }
    public UUID getTransactionId() { return transactionId; }
    public long getAmount() { return amount; }
    public String getCurrency() { return currency; }
    public String getChannel() { return channel; }
    public String getBin() { return bin; }
    public String getMaskedPan() { return maskedPan; }
    public String getMerchantId() { return merchantId; }
    public String getTerminalId() { return terminalId; }
    public String getIssuerService() { return issuerService; }
    public TransactionStatus getStatus() { return status; }
    public String getDeclineCode() { return declineCode; }
    public String getAuthorizationCode() { return authorizationCode; }
    public Instant getOtpExpiresAt() { return otpExpiresAt; }
    public Instant getRequestedAt() { return requestedAt; }
    public Instant getReceivedAt() { return receivedAt; }
    public Instant getRespondedAt() { return respondedAt; }
    public Instant getAuthorizedAt() { return authorizedAt; }
    public boolean isReversalPending() { return Boolean.TRUE.equals(reversalPending); }
    public Integer getRiskScore() { return riskScore; }
    public String getRiskSignals() { return riskSignals; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Long getVersion() { return version; }
}