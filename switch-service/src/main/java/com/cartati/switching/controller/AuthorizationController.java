
package com.cartati.switching.controller;

import com.cartati.switching.routing.AcquirerAuthorizationRequest;
import com.cartati.switching.routing.AcquirerAuthorizationResponse;
import com.cartati.switching.routing.AuthorizationRoutingService;
import com.cartati.switching.routing.OtpSubmission;
import java.util.UUID;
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

        return authorizationRoutingService.authorize(request);
    }

    /** État courant (contrat A→B) : relaie la lecture d'état vers l'émetteur, rend visible l'expiration. */
    @GetMapping("/{transactionId}")
    public AcquirerAuthorizationResponse getState(@PathVariable String transactionId) {
        return authorizationRoutingService.getState(UUID.fromString(transactionId));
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
}
