package com.cartati.switching.config;

import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.web.client.RestClientBuilderConfigurer;
import org.springframework.boot.web.client.ClientHttpRequestFactories;
import org.springframework.boot.web.client.ClientHttpRequestFactorySettings;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.time.Duration;

@Configuration
public class IssuerClientConfig {

    /**
     * CFL-74 : au plus 6 s par appel à la banque (annulation, capture, remboursement, OTP, lecture d'état).
     * Plus que les 5 s du TimeLimiter : c'est lui qui interrompt une autorisation, puis l'annule.
     */
    @Bean
    @LoadBalanced
    public RestClient.Builder issuerRestClientBuilder(RestClientBuilderConfigurer configurer) {
        return serviceClient(configurer).requestFactory(within(Duration.ofSeconds(6)));
    }

    /** CFL-45 : au plus 2 s pour token-service, puis 5 s pour la banque. L'appel à la banque a son TimeLimiter. */
    @Bean
    @LoadBalanced
    public RestClient.Builder tokenRestClientBuilder(RestClientBuilderConfigurer configurer) {
        return serviceClient(configurer).requestFactory(within(Duration.ofSeconds(1)));
    }

    private static ClientHttpRequestFactory within(Duration readTimeout) {
        return ClientHttpRequestFactories.get(ClientHttpRequestFactorySettings.DEFAULTS
                .withConnectTimeout(Duration.ofSeconds(1))
                .withReadTimeout(readTimeout));
    }

    private static RestClient.Builder serviceClient(RestClientBuilderConfigurer configurer) {
        // On applique les HttpMessageConverters configures par Spring Boot (ObjectMapper partage :
        // JavaTimeModule + WRITE_DATES_AS_TIMESTAMPS=false) -> dates serialisees en ISO-8601 UTC,
        // conformement au contrat B -> C. @LoadBalanced et l'ordre des convertisseurs sont preserves.
        return configurer.configure(RestClient.builder())
                // Contrat B → C : X-Correlation-Id transmis inchangé
                .requestInterceptor((request, body, execution) -> {
                    String correlationId = MDC.get(LoggingContextFilter.CORRELATION_ID_KEY);
                    if (correlationId != null) {
                        request.getHeaders().set(LoggingContextFilter.CORRELATION_ID_HEADER, correlationId);
                    }
                    try {
                        return execution.execute(request, body);
                    } catch (IllegalArgumentException | IllegalStateException noInstance) {
                        // CFL-42 : banque absente d'Eureka. C'est une panne (503), pas une demande invalide (400).
                        throw new IOException("Aucune instance disponible pour " + request.getURI().getHost(),
                                noInstance);
                    }
                });
    }
}
