package com.cartati.switching.routing;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.util.UUID;

/** CFL-45 : échange le token et le cryptogramme d'un QR contre la carte, auprès de token-service. */
@Component
public class TokenClient {

    private static final Logger log = LoggerFactory.getLogger(TokenClient.class);

    private final RestClient restClient;

    public TokenClient(RestClient.Builder tokenRestClientBuilder) {
        this.restClient = tokenRestClientBuilder.build();
    }

    public Detokenization detokenize(AcquirerAuthorizationRequest request) {
        record DetokenizeRequest(
                String token, String cryptogram, UUID transactionId, String merchantId, String terminalId) {}
        try {
            return restClient.post()
                    .uri("http://token-service/api/v1/detokenizations")
                    .header("X-Transaction-Id", request.transactionId().toString())
                    .body(new DetokenizeRequest(request.wallet().token(), request.wallet().cryptogram(),
                            request.transactionId(), request.merchant().merchantId(), request.merchant().terminalId()))
                    .retrieve()
                    .body(Detokenization.class);
        } catch (ResourceAccessException unreachable) {
            // Réponse 503 à A. Le même paiement peut être renvoyé : token-service le reconnaît.
            log.warn("[transactionId={}] token-service injoignable", request.transactionId());
            throw unreachable;
        }
    }

    /** {@code result} : ACCEPTE, REJEU, EXPIRE ou INCONNU. La carte n'est présente que si ACCEPTE. */
    public record Detokenization(String result, String pan, Integer expiryMonth, Integer expiryYear) {

        public boolean accepted() {
            return "ACCEPTE".equals(result);
        }

        /** Règle commune n° 8 : jamais de PAN dans un log, même par erreur. */
        @Override
        public String toString() {
            return "Detokenization[result=" + result + ", card redacted]";
        }
    }
}
