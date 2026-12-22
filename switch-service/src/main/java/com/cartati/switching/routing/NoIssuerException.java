package com.cartati.switching.routing;

import java.util.UUID;

/** Transaction refusée par le switch lui-même (BIN inconnu) : aucun émetteur, donc aucune opération possible. */
public class NoIssuerException extends RuntimeException {

    public NoIssuerException(UUID transactionId) {
        super("Transaction refusée sans émetteur, opération impossible : " + transactionId);
    }
}
