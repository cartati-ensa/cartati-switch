package com.cartati.switching.routing;

import java.time.Instant;
import java.util.UUID;

public record AcquirerAuthorizationRequest(
        UUID transactionId,
        long amount,
        String currency,
        String channel,
        CardData card,
        MerchantData merchant,
        Instant requestedAt
) {

    public record CardData(
            String pan,
            int expiryMonth,
            int expiryYear,
            String cvv
    ) {
        /** Règle commune n° 8 : ni PAN, ni CVV dans un log, même par erreur. */
        @Override
        public String toString() {
            return "CardData[redacted]";
        }
    }

    public record MerchantData(
            String merchantId,
            String name,
            String terminalId,
            String mcc,
            String country
    ) {}
}
