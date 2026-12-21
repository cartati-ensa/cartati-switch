package com.cartati.switching.journal;

import java.util.UUID;

/** CFL-40 : transactionId déjà utilisé pour une demande au contenu différent (contrat A→B : 409). */
public class IdempotencyConflictException extends RuntimeException {

    public IdempotencyConflictException(UUID transactionId) {
        super("transactionId déjà utilisé avec un contenu différent : " + transactionId);
    }
}
