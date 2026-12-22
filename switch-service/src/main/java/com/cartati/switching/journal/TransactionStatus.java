package com.cartati.switching.journal;


import java.util.Locale;

public enum TransactionStatus {
    EN_ATTENTE,
    AUTORISEE,
    REFUSEE,
    ANNULEE,
    CAPTUREE,
    REMBOURSEE;

    /**
     * Transitions admises au journal (CFL-23). Le switch peut avoir manqué une réponse intermédiaire
     * (réseau) : on accepte d'avancer directement (ex. EN_ATTENTE → CAPTUREE), jamais de reculer. Une réponse
     * arrivée en retard ne peut donc pas remettre AUTORISEE un paiement déjà capturé ou annulé.
     */
    public boolean canMoveTo(TransactionStatus next) {
        if (this == next) {
            return true;
        }
        return switch (this) {
            case EN_ATTENTE -> true;
            case AUTORISEE -> next == CAPTUREE || next == REMBOURSEE || next == ANNULEE;
            case CAPTUREE -> next == REMBOURSEE;
            case REFUSEE, ANNULEE, REMBOURSEE -> false;
        };
    }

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