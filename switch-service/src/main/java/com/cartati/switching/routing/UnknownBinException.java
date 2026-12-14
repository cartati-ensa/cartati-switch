package com.cartati.switching.routing;

public class UnknownBinException extends RuntimeException {

    public UnknownBinException() {
        super("No issuer configured for this BIN");
    }
}
