package com.cartati.switching.config;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationFilter;
import io.micrometer.observation.ObservationPredicate;
import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.observation.ClientRequestObservationContext;
import org.springframework.http.server.observation.ServerRequestObservationContext;

import java.util.regex.Pattern;

/** CFL-63 : retrouver un paiement dans Zipkin avec la recherche {@code tagQuery=transactionId=...}. */
@Configuration
public class TracingConfig {

    private static final Pattern UUID_FORMAT = Pattern.compile("^[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$");

    /**
     * Tag transactionId sur chaque requête HTTP reçue ou envoyée. « High cardinality » : il va dans les
     * traces mais pas dans les métriques, où chaque paiement créerait une nouvelle série.
     */
    @Bean
    public ObservationFilter transactionIdTag() {
        return context -> {
            String transactionId = transactionIdOf(context);
            if (transactionId != null && UUID_FORMAT.matcher(transactionId).matches()) {
                context.addHighCardinalityKeyValue(
                        KeyValue.of(LoggingContextFilter.TRANSACTION_ID_KEY, transactionId));
            }
            return context;
        };
    }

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

    private static String transactionIdOf(Observation.Context context) {
        String header = null;
        if (context instanceof ServerRequestObservationContext server) {
            header = server.getCarrier().getHeader(LoggingContextFilter.TRANSACTION_ID_HEADER);
        } else if (context instanceof ClientRequestObservationContext client && client.getCarrier() != null) {
            header = client.getCarrier().getHeaders().getFirst(LoggingContextFilter.TRANSACTION_ID_HEADER);
        } else {
            return null;
        }
        // Lecture d'état (GET) : pas d'en-tête dans le contrat, le contrôleur a mis l'identifiant dans le MDC.
        return header != null ? header : MDC.get(LoggingContextFilter.TRANSACTION_ID_KEY);
    }
}
