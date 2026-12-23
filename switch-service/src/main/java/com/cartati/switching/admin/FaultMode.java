package com.cartati.switching.admin;

/**
 * CFL-43 : modes de panne injectables en live par l'encadrant.
 *
 * <ul>
 *   <li>BANQUE_LENTE        — la banque répond après 8 s : timeout à 5 s, puis reversal automatique (CFL-41)</li>
 *   <li>BANQUE_INDISPONIBLE — la banque est injoignable, rien ne part (503)</li>
 *   <li>REPONSE_PERDUE      — la banque a réservé l'argent mais sa réponse n'arrive pas : reversal automatique</li>
 *   <li>MESSAGE_DUPLIQUE    — la même demande part deux fois : une seule réservation (idempotence de C)</li>
 * </ul>
 */
public enum FaultMode {
    BANQUE_LENTE,
    BANQUE_INDISPONIBLE,
    REPONSE_PERDUE,
    MESSAGE_DUPLIQUE
}
