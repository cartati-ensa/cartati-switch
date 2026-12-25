package com.cartati.switching.routing;

import java.time.Instant;
import java.util.UUID;

public record AcquirerAuthorizationRequest(
        UUID transactionId,
        long amount,
        String currency,
        String channel,
        CardData card,
        WalletData wallet,
        MerchantData merchant,
        Instant requestedAt
) {

    /** Paiement par carte, sans portefeuille mobile. */
    public AcquirerAuthorizationRequest(UUID transactionId, long amount, String currency, String channel,
                                        CardData card, MerchantData merchant, Instant requestedAt) {
        this(transactionId, amount, currency, channel, card, null, merchant, requestedAt);
    }

    /** CFL-45 : la même demande, avec la carte retrouvée par token-service. */
    AcquirerAuthorizationRequest withCard(CardData detokenized) {
        return new AcquirerAuthorizationRequest(
                transactionId, amount, currency, channel, detokenized, wallet, merchant, requestedAt);
    }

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

    /** CFL-45 : contenu du QR code (canal MOBILE_WALLET). */
    public record WalletData(String token, String cryptogram) {
        @Override
        public String toString() {
            return "WalletData[redacted]";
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
