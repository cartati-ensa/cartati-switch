
package com.cartati.switching.controller;

import com.cartati.switching.config.LoggingContextFilter;
import com.cartati.switching.routing.AcquirerAuthorizationRequest;
import com.cartati.switching.routing.AcquirerAuthorizationResponse;
import com.cartati.switching.routing.AuthorizationRoutingService;
import com.cartati.switching.routing.CancelRequest;
import com.cartati.switching.routing.CaptureRequest;
import com.cartati.switching.routing.OtpSubmission;
import com.cartati.switching.routing.RefundRequest;
import com.cartati.switching.routing.RefundResponse;
import jakarta.validation.Valid;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/authorizations")
public class AuthorizationController {

    private final AuthorizationRoutingService authorizationRoutingService;

    public AuthorizationController(
            AuthorizationRoutingService authorizationRoutingService
    ) {
        this.authorizationRoutingService = authorizationRoutingService;
    }

    @PostMapping
    public AcquirerAuthorizationResponse authorize(
            @RequestHeader("X-Transaction-Id") String transactionId,
            @RequestBody AcquirerAuthorizationRequest request
    ) {
        if (request.transactionId() == null ||
                !transactionId.equals(request.transactionId().toString())) {
            throw new IllegalArgumentException(
                    "X-Transaction-Id does not match transactionId"
            );
        }

        // Champs exigés par le contrat : sans eux, le refus doit être un 400, pas une erreur 500 après journalisation
        if (request.merchant() == null || isBlank(request.merchant().merchantId())
                || isBlank(request.currency()) || isBlank(request.channel()) || request.requestedAt() == null) {
            throw new IllegalArgumentException("currency, channel, merchant.merchantId and requestedAt are required");
        }

        // CFL-45 : le contrat exige soit une carte, soit un portefeuille (canal MOBILE_WALLET uniquement)
        boolean mobile = "MOBILE_WALLET".equals(request.channel());
        if (mobile != (request.wallet() != null) || mobile == (request.card() != null)) {
            throw new IllegalArgumentException("wallet is required for MOBILE_WALLET, card for other channels");
        }
        if (mobile && !(validWalletField(request.wallet().token())
                && validWalletField(request.wallet().cryptogram()))) {
            throw new IllegalArgumentException("wallet.token and wallet.cryptogram must be 8 to 64 characters");
        }

        if (request.amount() <= 0) {
            throw new IllegalArgumentException("amount must be at least 1");
        }

        return authorizationRoutingService.authorize(request);
    }

    /** État courant (contrat A→B) : relaie la lecture d'état vers l'émetteur, rend visible l'expiration. */
    @GetMapping("/{transactionId}")
    public AcquirerAuthorizationResponse getState(@PathVariable String transactionId) {
        UUID id = UUID.fromString(transactionId);
        // Pas d'en-tête X-Transaction-Id sur ce GET : logs et trace le prennent ici (retiré par LoggingContextFilter)
        MDC.put(LoggingContextFilter.TRANSACTION_ID_KEY, id.toString());
        return authorizationRoutingService.getState(id);
    }

    /** CFL-48 : relais de l'OTP saisi par le client vers l'émetteur (A -> B -> C). */
    @PostMapping("/{transactionId}/otp")
    public AcquirerAuthorizationResponse submitOtp(
            @PathVariable String transactionId,
            @RequestHeader("X-Transaction-Id") String transactionIdHeader,
            @RequestBody OtpSubmission request
    ) {
        if (!transactionId.equals(transactionIdHeader)) {
            throw new IllegalArgumentException("X-Transaction-Id does not match transactionId");
        }
        if (request == null || request.otp() == null || !request.otp().matches("^[0-9]{6}$")) {
            throw new IllegalArgumentException("otp must be 6 digits");
        }
        return authorizationRoutingService.submitOtp(UUID.fromString(transactionId), request.otp());
    }

    /** CFL-69 : annulation A→B→C — EN_ATTENTE ou AUTORISEE → ANNULEE. */
    @PostMapping("/{transactionId}/cancel")
    public AcquirerAuthorizationResponse cancel(
            @PathVariable UUID transactionId,
            @RequestHeader("X-Transaction-Id") String transactionIdHeader,
            @Valid @RequestBody CancelRequest request
    ) {
        if (!transactionId.toString().equals(transactionIdHeader)) {
            throw new IllegalArgumentException("X-Transaction-Id does not match transactionId");
        }
        return authorizationRoutingService.cancel(transactionId, request.reason());
    }

    /** CFL-69 : capture A→B→C — AUTORISEE → CAPTUREE. */
    @PostMapping("/{transactionId}/capture")
    public AcquirerAuthorizationResponse capture(
            @PathVariable UUID transactionId,
            @RequestHeader("X-Transaction-Id") String transactionIdHeader,
            @Valid @RequestBody CaptureRequest request
    ) {
        if (!transactionId.toString().equals(transactionIdHeader)) {
            throw new IllegalArgumentException("X-Transaction-Id does not match transactionId");
        }
        return authorizationRoutingService.capture(transactionId, request.amount());
    }

    /** CFL-69 : remboursement A→B→C — CAPTUREE → REMBOURSEE (ou reste CAPTUREE si partiel). */
    @PostMapping("/{transactionId}/refunds")
    public RefundResponse refund(
            @PathVariable UUID transactionId,
            @RequestHeader("X-Transaction-Id") String transactionIdHeader,
            @Valid @RequestBody RefundRequest request
    ) {
        if (!transactionId.toString().equals(transactionIdHeader)) {
            throw new IllegalArgumentException("X-Transaction-Id does not match transactionId");
        }
        return authorizationRoutingService.refund(transactionId, request.refundId(), request.amount());
    }

    private static boolean validWalletField(String value) {
        return !isBlank(value) && value.length() >= 8 && value.length() <= 64;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
