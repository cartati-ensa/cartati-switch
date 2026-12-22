package com.cartati.switching.admin;

/**
 * CFL-43 : modes de panne injectables en live par l'encadrant.
 *
 * <ul>
 *   <li>BANQUE_LENTE       — délai artificiel de 8 s avant l'appel émetteur (déclenche le TimeLimiter CFL-41)</li>
 *   <li>BANQUE_INDISPONIBLE — lève une ResourceAccessException immédiate (émetteur injoignable → 503)</li>
 *   <li>REPONSE_PERDUE     — l'appel émetteur part mais la réponse est ignorée ; renvoie ANNULEE à A</li>
 *   <li>MESSAGE_DUPLIQUE   — rejoue la même requête deux fois vers l'émetteur (test idempotence)</li>
 * </ul>
 */
public enum FaultMode {
    BANQUE_LENTE,
    BANQUE_INDISPONIBLE,
    REPONSE_PERDUE,
    MESSAGE_DUPLIQUE
}
