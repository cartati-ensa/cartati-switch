package com.cartati.switching.journal;


import java.util.Locale;

public enum TransactionStatus {
    EN_ATTENTE,
    AUTORISEE,
    REFUSEE,
    ANNULEE,
    CAPTUREE,
    REMBOURSEE;

    public static TransactionStatus fromValue(String value) {
        if (value == null || value.isBlank()) {
            return EN_ATTENTE;
        }
        try {
            return TransactionStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknownStatus) {
            return EN_ATTENTE;
        }
    }
}