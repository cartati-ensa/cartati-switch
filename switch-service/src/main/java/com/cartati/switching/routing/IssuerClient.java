
package com.cartati.switching.routing;

import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class IssuerClient {

    /** Noms de service Eureka valides : lettres, chiffres et tirets uniquement. */
    private static final java.util.regex.Pattern SAFE_SERVICE_NAME =
            java.util.regex.Pattern.compile("^[a-zA-Z0-9\\-]+$");

    private final RestClient restClient;

    public IssuerClient(RestClient.Builder issuerRestClientBuilder) {
        this.restClient = issuerRestClientBuilder.build();
    }

    private static String validatedServiceName(String issuerService) {
        if (issuerService == null || !SAFE_SERVICE_NAME.matcher(issuerService).matches()) {
            throw new IllegalArgumentException("Nom de service émetteur invalide : " + issuerService);
        }
        return issuerService;
    }

    public IssuerAuthorizationResponse authorize(
            String issuerService,
            IssuerAuthorizationRequest request
    ) {
        return restClient.post()
                .uri("http://" + validatedServiceName(issuerService) + "/api/v1/authorizations")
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
                .uri("http://" + validatedServiceName(issuerService) + "/api/v1/authorizations/" + transactionId)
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
                .uri("http://" + validatedServiceName(issuerService) + "/api/v1/authorizations/" + transactionId + "/otp")
                .header("X-Transaction-Id", transactionId.toString())
                .body(new OtpSubmission(otp))
                .retrieve()
                .body(IssuerAuthorizationResponse.class);
    }

    /** CFL-69 : envoie un reversal à l'émetteur (annulation → ANNULEE). */
    public IssuerOperationResponse reverse(
            String issuerService,
            java.util.UUID transactionId,
            String reason
    ) {
        record ReversalRequest(java.util.UUID transactionId, String reason) {}
        return restClient.post()
                .uri("http://" + validatedServiceName(issuerService) + "/api/v1/reversals")
                .header("X-Transaction-Id", transactionId.toString())
                .body(new ReversalRequest(transactionId, reason))
                .retrieve()
                .body(IssuerOperationResponse.class);
    }

    /** CFL-69 : envoie une capture à l'émetteur (AUTORISEE → CAPTUREE). */
    public IssuerOperationResponse capture(
            String issuerService,
            java.util.UUID transactionId,
            long amountCents
    ) {
        record IssuercaptureRequest(java.util.UUID transactionId, long amountCents) {}
        return restClient.post()
                .uri("http://" + validatedServiceName(issuerService) + "/api/v1/captures")
                .header("X-Transaction-Id", transactionId.toString())
                .body(new IssuercaptureRequest(transactionId, amountCents))
                .retrieve()
                .body(IssuerOperationResponse.class);
    }

    /** CFL-69 : envoie un remboursement à l'émetteur (CAPTUREE → REMBOURSEE ou reste CAPTUREE si partiel). */
    public IssuerOperationResponse refund(
            String issuerService,
            java.util.UUID transactionId,
            java.util.UUID operationId,
            long amountCents
    ) {
        record IssuerRefundRequest(java.util.UUID operationId, java.util.UUID transactionId, long amountCents) {}
        return restClient.post()
                .uri("http://" + validatedServiceName(issuerService) + "/api/v1/refunds")
                .header("X-Transaction-Id", transactionId.toString())
                .body(new IssuerRefundRequest(operationId, transactionId, amountCents))
                .retrieve()
                .body(IssuerOperationResponse.class);
    }
}
