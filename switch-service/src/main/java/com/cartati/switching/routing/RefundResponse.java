package com.cartati.switching.routing;

import java.time.Instant;
import java.util.UUID;

/**
 * Réponse de POST /api/v1/authorizations/{transactionId}/refunds (contrat A→B, schéma RefundResponse).
 */
public record RefundResponse(
        UUID transactionId,
        UUID refundId,
        String refundStatus,
        String declineCode,
        long amount,
        String transactionStatus,
        long refundedAmount,
        Instant respondedAt
) {}
