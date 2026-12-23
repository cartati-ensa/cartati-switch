package com.cartati.switching.resilience;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.concurrent.Callable;

/**
 * CFL-42 : un disjoncteur par banque émettrice. Trop de pannes d'affilée : il s'ouvre et les demandes sont
 * refusées sans appeler la banque. Après une pause, un paiement d'essai décide s'il se referme.
 * Seuils et liste des pannes : application.yml, resilience4j.circuitbreaker.
 */
@Component
public class IssuerCircuitBreaker {

    private static final Logger log = LoggerFactory.getLogger(IssuerCircuitBreaker.class);

    private final CircuitBreakerRegistry registry;

    public IssuerCircuitBreaker(CircuitBreakerRegistry registry) {
        this.registry = registry;
        registry.getAllCircuitBreakers().forEach(IssuerCircuitBreaker::logTransitions);
        registry.getEventPublisher().onEntryAdded(event -> logTransitions(event.getAddedEntry()));
    }

    /**
     * @throws io.github.resilience4j.circuitbreaker.CallNotPermittedException circuit ouvert : rien n'est parti
     */
    public <T> T call(String issuerService, Callable<T> issuerCall) throws Exception {
        return registry.circuitBreaker(issuerService).executeCallable(issuerCall);
    }

    private static void logTransitions(CircuitBreaker circuitBreaker) {
        circuitBreaker.getEventPublisher().onStateTransition(event -> log.warn("Circuit breaker {} : {} -> {}",
                event.getCircuitBreakerName(),
                event.getStateTransition().getFromState(), event.getStateTransition().getToState()));
    }
}
