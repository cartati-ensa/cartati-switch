package com.cartati.switching.routing;

import java.time.Instant;
import java.util.UUID;

public record IssuerAuthorizationResponse(
        UUID transactionId,
        String status,
        String declineCode,
        String authorizationCode,
        boolean otpRequired,
        Instant otpExpiresAt,
        Long authorizedAmountCents,
        String maskedPan,
        String message,
        Instant respondedAt
) {
}
