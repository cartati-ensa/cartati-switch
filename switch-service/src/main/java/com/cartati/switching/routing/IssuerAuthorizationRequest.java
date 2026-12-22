package com.cartati.switching.routing;

import java.time.Instant;
import java.util.UUID;

public record IssuerAuthorizationRequest(
        UUID transactionId,
        String pan,
        int expiryMonth,
        int expiryYear,
        long amountCents,
        String currency,
        String channel,
        String merchantId,
        Instant requestedAt,
        String cvv,
        String merchantCountry
) {
    /** Règle commune n° 8 : ni PAN, ni CVV dans un log, même par erreur. */
    @Override
    public String toString() {
        return "IssuerAuthorizationRequest[transactionId=" + transactionId + ", card redacted]";
    }
}
