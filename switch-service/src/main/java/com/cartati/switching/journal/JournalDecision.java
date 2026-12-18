package com.cartati.switching.journal;

import java.time.Instant;

/**
 * CFL-48 : instantané immuable de la décision conservée au journal après enregistrement garde-fou.
 * Permet de bâtir une réponse A cohérente avec l'état réellement persisté (sans entité détachée).
 */
public record JournalDecision(
        TransactionStatus status,
        String declineCode,
        String authorizationCode,
        String maskedPan,
        long amount,
        String currency,
        Instant respondedAt) {
}
