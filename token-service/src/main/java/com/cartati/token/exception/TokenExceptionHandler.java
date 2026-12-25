package com.cartati.token.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;

/** Erreurs RFC 7807. Sans ce traitement, Spring écrirait dans les logs la valeur refusée, donc un PAN mal saisi. */
@RestControllerAdvice
public class TokenExceptionHandler {

    @ExceptionHandler(UnknownTokenException.class)
    ProblemDetail handleUnknownToken(UnknownTokenException ex) {
        return problem(HttpStatus.NOT_FOUND, "Unknown token", ex.getMessage(), "TOKEN_NOT_FOUND");
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    ProblemDetail handleInvalidRequest(Exception ex) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid request",
                "Champ absent ou mal formé", "VALIDATION_ERROR");
    }

    private static ProblemDetail problem(HttpStatus status, String title, String detail, String code) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        problem.setProperty("code", code);
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }
}
