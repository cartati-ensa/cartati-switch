package com.cartati.token.config;

import io.micrometer.observation.ObservationPredicate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.observation.ClientRequestObservationContext;
import org.springframework.http.server.observation.ServerRequestObservationContext;

/** CFL-63 : traces envoyées à Zipkin. */
@Configuration
public class TracingConfig {

    /** Sondes de santé (Docker) et appels à Eureka toutes les 30 s : ils noieraient les paiements dans Zipkin. */
    @Bean
    public ObservationPredicate ignoreTechnicalCalls() {
        return (name, context) -> {
            if (context instanceof ServerRequestObservationContext server) {
                return !server.getCarrier().getRequestURI().startsWith("/actuator");
            }
            if (context instanceof ClientRequestObservationContext client && client.getCarrier() != null) {
                return !client.getCarrier().getURI().getPath().startsWith("/eureka/");
            }
            return true;
        };
    }
}
