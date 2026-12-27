package com.cartati.switching.controller;

import com.cartati.switching.admin.AdminAccessDeniedException;
import com.cartati.switching.admin.MissingIdentityException;
import com.cartati.switching.journal.IdempotencyConflictException;
import com.cartati.switching.routing.NoIssuerException;
import com.cartati.switching.routing.UnknownTransactionException;
import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;

/**
 * CFL-48 : traduction des erreurs des routes du switch en réponses RFC 7807, sans exposer le corps
 * distant ni de donnée sensible. Les refus métier restent des réponses HTTP 200 (non concernés ici).
 */
@RestControllerAdvice
public class SwitchExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(SwitchExceptionHandler.class);

    private static final Pattern CONFLICT_CODE =
            Pattern.compile("\"code\"\\s*:\\s*\"(AMOUNT_EXCEEDED|IDEMPOTENCY_CONFLICT|INVALID_STATE)\"");

    /** Appel sans identité Gateway (X-User-Role absent). */
    @ExceptionHandler(MissingIdentityException.class)
    ProblemDetail handleMissingIdentity(MissingIdentityException ex) {
        return problem(HttpStatus.UNAUTHORIZED, "Authentification requise", ex.getMessage(), "UNAUTHENTICATED");
    }

    /** Rôle insuffisant (présent mais pas ADMIN). */
    @ExceptionHandler(AdminAccessDeniedException.class)
    ProblemDetail handleAdminAccessDenied(AdminAccessDeniedException ex) {
        return problem(HttpStatus.FORBIDDEN, "Accès refusé", ex.getMessage(), "FORBIDDEN");
    }

    /** transactionId absent du journal du switch. */
    @ExceptionHandler(UnknownTransactionException.class)
    ProblemDetail handleUnknownTransaction(UnknownTransactionException ex) {
        return problem(HttpStatus.NOT_FOUND, "Transaction not found", ex.getMessage(), "TRANSACTION_NOT_FOUND");
    }

    /** Refusée par le switch (BIN inconnu) : ni OTP, ni capture, ni annulation, ni remboursement possibles. */
    @ExceptionHandler(NoIssuerException.class)
    ProblemDetail handleNoIssuer(NoIssuerException ex) {
        return problem(HttpStatus.CONFLICT, "Invalid state", ex.getMessage(), "INVALID_STATE");
    }

    /** CFL-40 : même transactionId, contenu différent. */
    @ExceptionHandler(IdempotencyConflictException.class)
    ProblemDetail handleIdempotencyConflict(IdempotencyConflictException ex) {
        return problem(HttpStatus.CONFLICT, "Idempotency conflict", ex.getMessage(), "IDEMPOTENCY_CONFLICT");
    }

    /** OTP mal formé, en-tête/path incohérent, UUID invalide. */
    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail handleBadRequest(IllegalArgumentException ex) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid request", ex.getMessage(), "VALIDATION_ERROR");
    }

    /** CFL-74 : JSON illisible ou montant décimal. Le corps reçu n'est ni renvoyé ni journalisé. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail handleUnreadableBody(HttpMessageNotReadableException ex) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid request",
                "Corps de requête illisible : les montants sont des nombres entiers de centimes", "VALIDATION_ERROR");
    }

    /**
     * Erreur HTTP renvoyée par l'émetteur (via IssuerClient) : on relaie le statut 4xx tel quel
     * (404/409/400) sans recopier le corps distant ; un 5xx devient une indisponibilité (503).
     */
    @ExceptionHandler(HttpStatusCodeException.class)
    ProblemDetail handleIssuerHttpError(HttpStatusCodeException ex) {
        HttpStatusCode status = ex.getStatusCode();
        if (status.is5xxServerError()) {
            log.warn("Émetteur en erreur serveur ({}), réponse 503 au client", status.value());
            return problem(HttpStatus.SERVICE_UNAVAILABLE, "Issuer unavailable",
                    "L'émetteur est temporairement indisponible", "SERVICE_UNAVAILABLE");
        }
        HttpStatus mapped = HttpStatus.resolve(status.value());
        HttpStatus effective = mapped != null ? mapped : HttpStatus.BAD_GATEWAY;
        String code = switch (status.value()) {
            case 404 -> "TRANSACTION_NOT_FOUND";
            case 409 -> conflictCode(ex);
            case 400 -> "VALIDATION_ERROR";
            default -> "UPSTREAM_ERROR";
        };
        log.info("Erreur HTTP émetteur {} relayée au client", status.value());
        return problem(effective, "Issuer error", "L'émetteur a refusé l'opération", code);
    }

    /** Émetteur injoignable (timeout, connexion) → indisponibilité technique. */
    @ExceptionHandler(ResourceAccessException.class)
    ProblemDetail handleIssuerUnreachable(ResourceAccessException ex) {
        log.warn("Émetteur injoignable : {}", ex.getClass().getSimpleName());
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "Issuer unavailable",
                "L'émetteur est injoignable", "SERVICE_UNAVAILABLE");
    }

    /**
     * Le contrat A→B distingue trois conflits. On relit seulement le code de l'émetteur, dans une liste
     * fermée ; le reste de son corps de réponse n'est jamais relayé.
     */
    private static String conflictCode(HttpStatusCodeException ex) {
        Matcher matcher = CONFLICT_CODE.matcher(ex.getResponseBodyAsString());
        return matcher.find() ? matcher.group(1) : "INVALID_STATE";
    }

    private static ProblemDetail problem(HttpStatus status, String title, String detail, String code) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        problem.setProperty("code", code);
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }
}
