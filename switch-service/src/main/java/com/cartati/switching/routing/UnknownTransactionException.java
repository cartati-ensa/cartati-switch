package com.cartati.switching.routing;

import java.util.UUID;

/** CFL-48 : OTP reçu pour un transactionId absent du journal du switch. */
public class UnknownTransactionException extends RuntimeException {

    public UnknownTransactionException(UUID transactionId) {
        super("Transaction inconnue du switch : " + transactionId);
    }
}
