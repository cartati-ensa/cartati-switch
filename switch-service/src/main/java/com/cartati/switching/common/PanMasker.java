package com.cartati.switching.common;

/**
 * Masquage du numéro de carte (PAN), utilisé partout dans le switch.
 * Règle commune : on ne garde que les 6 premiers et les 4 derniers chiffres.
 */
public final class PanMasker {

    private static final int BIN_LENGTH = 6;
    private static final int LAST_DIGITS = 4;

    private PanMasker() {
    }

    public static String mask(String pan) {
        if (pan == null || pan.isBlank()) {
            return null;
        }
        String digits = pan.trim();
        if (digits.length() <= BIN_LENGTH + LAST_DIGITS) {
            return "*".repeat(digits.length());
        }
        int hidden = digits.length() - BIN_LENGTH - LAST_DIGITS;
        return digits.substring(0, BIN_LENGTH)
                + "*".repeat(hidden)
                + digits.substring(digits.length() - LAST_DIGITS);
    }


    public static String bin(String pan) {
        if (pan == null || pan.trim().length() < BIN_LENGTH) {
            return null;
        }
        return pan.trim().substring(0, BIN_LENGTH);
    }
}