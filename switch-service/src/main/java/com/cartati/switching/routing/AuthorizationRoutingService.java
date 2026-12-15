package com.cartati.switching.routing;

import org.springframework.stereotype.Service;

import java.time.Instant;

@Service
public class AuthorizationRoutingService {

    private final BinRoutingService binRoutingService;
    private final IssuerClient issuerClient;

    public AuthorizationRoutingService(
            BinRoutingService binRoutingService,
            IssuerClient issuerClient
    ) {
        this.binRoutingService = binRoutingService;
        this.issuerClient = issuerClient;
    }


    public AcquirerAuthorizationResponse authorize(
            AcquirerAuthorizationRequest request
    ) {
        if ("MOBILE_WALLET".equals(request.channel()) || request.card() == null) {
            return new AcquirerAuthorizationResponse(
                    request.transactionId(),
                    "REFUSEE",
                    "SUSPICION_FRAUDE",
                    "Canal MOBILE_WALLET non encore supporté par le routage BIN",
                    null,
                    false,
                    null,
                    null,
                    request.amount(),
                    null,
                    null,
                    request.currency(),
                    Instant.now()
            );
        }

        String pan = request.card().pan();

        String issuerService;

        try {
            issuerService = binRoutingService.resolveIssuer(pan);
        } catch (UnknownBinException exception) {
            String maskedPan = pan.substring(0, 6) + "******" + pan.substring(12);

            return new AcquirerAuthorizationResponse(
                    request.transactionId(),
                    "REFUSEE",
                    null,
                    "Aucun émetteur configuré pour ce BIN",
                    null,
                    false,
                    null,
                    maskedPan,
                    request.amount(),
                    null,
                    null,
                    request.currency(),
                    Instant.now()
            );
        }

        IssuerAuthorizationRequest issuerRequest =
                new IssuerAuthorizationRequest(
                        request.transactionId(),
                        pan,
                        request.card().expiryMonth(),
                        request.card().expiryYear(),
                        request.amount(),
                        request.currency(),
                        request.channel(),
                        request.merchant().merchantId(),
                        request.requestedAt(),
                        request.card().cvv(),
                        request.merchant().country()
                );

        IssuerAuthorizationResponse issuerResponse =
                issuerClient.authorize(issuerService, issuerRequest);

        return new AcquirerAuthorizationResponse(
                issuerResponse.transactionId(),
                issuerResponse.status(),
                issuerResponse.declineCode(),
                issuerResponse.message(),
                issuerResponse.authorizationCode(),
                issuerResponse.otpRequired(),
                issuerResponse.otpExpiresAt(),
                issuerResponse.maskedPan(),
                request.amount(),
                null,
                null,
                request.currency(),
                issuerResponse.respondedAt() != null
                        ? issuerResponse.respondedAt()
                        : Instant.now()
        );
    }
}
