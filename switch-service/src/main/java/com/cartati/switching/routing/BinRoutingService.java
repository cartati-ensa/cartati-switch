package com.cartati.switching.routing;

import org.springframework.stereotype.Service;

@Service
public class BinRoutingService {

    private static final int BIN_LENGTH = 6;

    private final BinRoutingProperties properties;

    public BinRoutingService(BinRoutingProperties properties) {
        this.properties = properties;
    }

    /**
     * Extrait les six premiers chiffres du PAN.
     */
    public String extractBin(String pan) {
        if (pan == null || !pan.matches("\\d{16}")) {
            throw new IllegalArgumentException("Invalid card number");
        }

        return pan.substring(0, BIN_LENGTH);
    }

    /**
     * Retourne le nom du service émetteur associé au BIN.
     */
    public String resolveIssuer(String pan) {
        String bin = extractBin(pan);

        String issuer = properties.getBinToIssuer().get(bin);

        if (issuer == null || issuer.isBlank()) {
            throw new UnknownBinException();
        }

        return issuer;
    }
}
