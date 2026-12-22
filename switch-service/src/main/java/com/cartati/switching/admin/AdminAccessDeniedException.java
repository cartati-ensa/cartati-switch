package com.cartati.switching.admin;

/** Rôle présent mais insuffisant pour l'opération admin demandée. */
public class AdminAccessDeniedException extends RuntimeException {
    public AdminAccessDeniedException() {
        super("Opération réservée à l'administrateur");
    }
}
