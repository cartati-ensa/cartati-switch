package com.cartati.switching.routing;

import java.time.Instant;
import java.util.UUID;

/**
 * Réponse de l'émetteur pour reversal, capture et remboursement (contrat B→C, schéma OperationResponse).
 */
public record IssuerOperationResponse(
        UUID transactionId,
        UUID operationId,
        String result,
        String declineCode,
        String transactionStatus,
        Long capturedAmountCents,
        Long refundedAmountCents,
        String message,
        Instant respondedAt
) {}
