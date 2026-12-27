package com.cartati.switching.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

/**
 * Custom application-level metrics for the Switch Service.
 *
 * <p>Resilience4j circuit-breaker and TimeLimiter metrics
 * ({@code resilience4j.circuitbreaker.*}, {@code resilience4j.timelimiter.calls})
 * are registered automatically by {@code CircuitBreakerMetricsAutoConfiguration} and
 * {@code TimeLimiterMetricsAutoConfiguration} once a {@code MeterRegistry} bean is present.
 * This class adds only the two custom metric families that those auto-configurations do not cover.
 *
 * <h3>cartati_payment_operation_duration_seconds</h3>
 * Measures the wall-clock time of the outbound Issuer authorization call, from the moment
 * {@code circuitBreaker.call()} is entered to the moment control leaves that try/catch block
 * (success, timeout, circuit-open, or network error). Journal writes and fraud checks are
 * outside the boundary.
 *
 * <h3>cartati_upstream_timeouts_total</h3>
 * Incremented exactly once per confirmed {@link java.util.concurrent.TimeoutException} raised
 * by the Resilience4j TimeLimiter. Never incremented for {@code ResourceAccessException},
 * connection refusals, HTTP errors, or circuit-open rejections.
 * The {@code upstream} label carries the Eureka service name (low-cardinality, finite allowlist
 * driven by the BIN routing table). The {@code operation} label is the fixed value
 * {@code "authorize"}.
 */
@Component
public class PaymentMetrics {

    private static final String OPERATION_AUTHORIZE = "issuer_authorize";
    private static final String UPSTREAM_ISSUER     = "issuer-service";

    private final Timer authorizeDurationTimer;
    private final Counter issuerAuthorizeTimeouts;

    public PaymentMetrics(MeterRegistry registry) {
        this.authorizeDurationTimer = Timer.builder("cartati.payment.operation.duration")
                .description("Latency of the outbound Issuer authorization call (circuit-breaker + TimeLimiter boundary)")
                .tag("operation", OPERATION_AUTHORIZE)
                .register(registry);

        this.issuerAuthorizeTimeouts = Counter.builder("cartati.upstream.timeouts")
                .description("Number of confirmed TimeLimiter timeouts on outbound Issuer calls")
                .tag("upstream", UPSTREAM_ISSUER)
                .tag("operation", "authorize")
                .register(registry);
    }

    /** Returns the timer used to record Issuer authorization call duration. */
    public Timer authorizeDurationTimer() {
        return authorizeDurationTimer;
    }

    /** Increments the timeout counter. Call only on a confirmed {@link java.util.concurrent.TimeoutException}. */
    public void incrementIssuerAuthorizeTimeout() {
        issuerAuthorizeTimeouts.increment();
    }
}
