package com.cartati.switching.routing;

import jakarta.validation.constraints.NotBlank;

/**
 * Corps de POST /api/v1/authorizations/{transactionId}/cancel (contrat A→B).
 * reason : MERCHANT_CANCEL | CUSTOMER_CANCEL | ACQUIRER_TIMEOUT
 */
public record CancelRequest(@NotBlank String reason) {}
