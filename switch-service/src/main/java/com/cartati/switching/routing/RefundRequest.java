package com.cartati.switching.routing;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/**
 * Corps de POST /api/v1/authorizations/{transactionId}/refunds (contrat A→B).
 * refundId : clé d'idempotence générée par A.
 * amount   : montant en centimes.
 */
public record RefundRequest(
        @NotNull UUID refundId,
        @Min(1) long amount
) {}
