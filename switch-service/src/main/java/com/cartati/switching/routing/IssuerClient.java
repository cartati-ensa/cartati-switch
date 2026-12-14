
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
}
