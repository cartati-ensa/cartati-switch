package com.cartati.switching.routing;

import java.time.Instant;
import java.util.UUID;

public record AcquirerAuthorizationResponse(
        UUID transactionId,
        String status,
        String declineCode,
        String message,
        String authorizationCode,
        boolean otpRequired,
        Instant otpExpiresAt,
        String maskedPan,
        long amount,
        Long capturedAmount,
        Long refundedAmount,
        String currency,
        Instant respondedAt
) {}
