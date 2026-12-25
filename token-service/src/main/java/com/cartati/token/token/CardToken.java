package com.cartati.token.token;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** CFL-45 : un token et la carte qu'il remplace. Le PAN n'est enregistré que chiffré. */
@Entity
@Table(name = "card_token")
public class CardToken {

    @Id
    @Column(length = 64)
    private String token;

    @Column(name = "encrypted_pan", nullable = false, updatable = false, length = 128)
    private String encryptedPan;

    @Column(name = "masked_pan", nullable = false, updatable = false, length = 19)
    private String maskedPan;

    @Column(name = "expiry_month", nullable = false, updatable = false)
    private int expiryMonth;

    @Column(name = "expiry_year", nullable = false, updatable = false)
    private int expiryYear;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected CardToken() {
    }

    public CardToken(String token, String encryptedPan, String maskedPan, int expiryMonth, int expiryYear,
                     Instant createdAt) {
        this.token = token;
        this.encryptedPan = encryptedPan;
        this.maskedPan = maskedPan;
        this.expiryMonth = expiryMonth;
        this.expiryYear = expiryYear;
        this.createdAt = createdAt;
    }

    public String getToken() { return token; }
    public String getEncryptedPan() { return encryptedPan; }
    public String getMaskedPan() { return maskedPan; }
    public int getExpiryMonth() { return expiryMonth; }
    public int getExpiryYear() { return expiryYear; }
}
