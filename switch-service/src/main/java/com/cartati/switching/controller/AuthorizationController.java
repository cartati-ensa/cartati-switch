
package com.cartati.switching.controller;

import com.cartati.switching.routing.AcquirerAuthorizationRequest;
import com.cartati.switching.routing.AcquirerAuthorizationResponse;
import com.cartati.switching.routing.AuthorizationRoutingService;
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
}
