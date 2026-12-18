
package com.cartati.switching.routing;

import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class IssuerClient {

    private final RestClient restClient;

    public IssuerClient(RestClient.Builder issuerRestClientBuilder) {
        this.restClient = issuerRestClientBuilder.build();
    }

    public IssuerAuthorizationResponse authorize(
            String issuerService,
            IssuerAuthorizationRequest request
    ) {
        return restClient.post()
                .uri("http://" + issuerService + "/api/v1/authorizations")
                .header("X-Transaction-Id", request.transactionId().toString())
                .body(request)
                .retrieve()
                .body(IssuerAuthorizationResponse.class);
    }

    /** CFL-48 : lecture d'état (GET) chez l'émetteur ; rend visible l'expiration d'un OTP abandonné. */
    public IssuerAuthorizationResponse getState(
            String issuerService,
            java.util.UUID transactionId
    ) {
        return restClient.get()
                .uri("http://" + issuerService + "/api/v1/authorizations/" + transactionId)
                .header("X-Transaction-Id", transactionId.toString())
                .retrieve()
                .body(IssuerAuthorizationResponse.class);
    }

    /** CFL-48 : relais de l'OTP saisi par le client vers l'émetteur. L'OTP n'est jamais journalisé. */
    public IssuerAuthorizationResponse submitOtp(
            String issuerService,
            java.util.UUID transactionId,
            String otp
    ) {
        return restClient.post()
                .uri("http://" + issuerService + "/api/v1/authorizations/" + transactionId + "/otp")
                .header("X-Transaction-Id", transactionId.toString())
                .body(new OtpSubmission(otp))
                .retrieve()
                .body(IssuerAuthorizationResponse.class);
    }
}
