package com.cartati.token.exception;

public class UnknownTokenException extends RuntimeException {

    public UnknownTokenException() {
        super("Token inconnu");
    }
}
