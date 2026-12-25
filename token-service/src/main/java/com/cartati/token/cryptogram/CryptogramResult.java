package com.cartati.token.cryptogram;

/** Résultat du contrôle d'un cryptogramme. */
public enum CryptogramResult {
    ACCEPTE,
    /** Déjà utilisé par un autre paiement. */
    REJEU,
    EXPIRE,
    /** Cryptogramme jamais émis, ou émis pour un autre token. */
    INCONNU
}
