package com.cartati.switching.routing;

import jakarta.validation.constraints.Min;

/**
 * Corps de POST /api/v1/authorizations/{transactionId}/capture (contrat A→B).
 * amount : montant en centimes, ≤ montant autorisé.
 */
public record CaptureRequest(@Min(1) long amount) {}
