package com.cartati.switching.metrics;

import com.cartati.switching.admin.FaultModeHolder;
import com.cartati.switching.fraud.FraudDetectionService;
import com.cartati.switching.journal.JournalDecision;
import com.cartati.switching.journal.TransactionJournalEntry;
import com.cartati.switching.journal.TransactionJournalService;
import com.cartati.switching.journal.TransactionJournalService.IdempotentJournalResult;
import com.cartati.switching.journal.TransactionStatus;
import com.cartati.switching.resilience.IssuerCircuitBreaker;
import com.cartati.switching.routing.AcquirerAuthorizationRequest;
import com.cartati.switching.routing.AcquirerAuthorizationRequest.CardData;
import com.cartati.switching.routing.AcquirerAuthorizationRequest.MerchantData;
import com.cartati.switching.routing.AuthorizationRoutingService;
import com.cartati.switching.routing.BinRoutingService;
import com.cartati.switching.routing.IssuerAuthorizationResponse;
import com.cartati.switching.routing.IssuerClient;
import com.cartati.switching.routing.IssuerOperationResponse;
import com.cartati.switching.routing.TokenClient;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedTimeLimiterMetrics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.client.ResourceAccessException;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Tests for {@link PaymentMetrics} in isolation and through {@link AuthorizationRoutingService},
 * plus Prometheus registry verification for all expected metric families.
 */
@ExtendWith(MockitoExtension.class)
class PaymentMetricsTest {

    private static final UUID TX_ID  = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");
    private static final String ISSUER = "issuer-service";

    @Mock private BinRoutingService binRoutingService;
    @Mock private IssuerClient issuerClient;
    @Mock private TokenClient tokenClient;
    @Mock private TransactionJournalService journalService;
    @Mock private FraudDetectionService fraudDetection;

    private SimpleMeterRegistry registry;
    private PaymentMetrics metrics;
    private TransactionJournalEntry journalEntry;

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        metrics  = new PaymentMetrics(registry);

        journalEntry = TransactionJournalEntry.newRequest(
                TX_ID, 10000L, "MAD", "ECOMMERCE",
                "400000", "400000******7899",
                "M-0001", "WEB-01", ISSUER,
                Instant.parse("2026-12-14T10:00:00Z"),
                Instant.parse("2026-12-14T10:00:00Z")
        );
    }

    // ── Unit tests for PaymentMetrics bean ────────────────────────────────────

    @Test
    void authorizeDurationTimer_isRegisteredWithExpectedNameAndTag() {
        Timer timer = registry.find("cartati.payment.operation.duration")
                .tag("operation", "issuer_authorize")
                .timer();
        assertNotNull(timer, "cartati.payment.operation.duration{operation=issuer_authorize} must be registered");
    }

    @Test
    void timeoutCounter_isRegisteredWithExpectedNameAndTags() {
        Counter counter = registry.find("cartati.upstream.timeouts")
                .tag("upstream", "issuer-service")
                .tag("operation", "authorize")
                .counter();
        assertNotNull(counter, "cartati.upstream.timeouts{upstream=issuer-service,operation=authorize} must be registered");
    }

    @Test
    void incrementIssuerAuthorizeTimeout_incrementsByOne() {
        double before = registry.find("cartati.upstream.timeouts")
                .tag("upstream", "issuer-service").tag("operation", "authorize")
                .counter().count();
        metrics.incrementIssuerAuthorizeTimeout();
        double after = registry.find("cartati.upstream.timeouts")
                .tag("upstream", "issuer-service").tag("operation", "authorize")
                .counter().count();
        assertEquals(1.0, after - before, 0.001);
    }

    // ── Recording through AuthorizationRoutingService ─────────────────────────

    private AuthorizationRoutingService serviceWith(TimeLimiterRegistry tlr, IssuerCircuitBreaker cb) {
        return new AuthorizationRoutingService(
                binRoutingService, issuerClient, tokenClient, journalService,
                tlr, cb, new FaultModeHolder(), fraudDetection, metrics);
    }

    private TimeLimiterRegistry generousRegistry() {
        return TimeLimiterRegistry.of(
                TimeLimiterConfig.custom().timeoutDuration(Duration.ofSeconds(10)).build());
    }

    private TimeLimiterRegistry shortRegistry() {
        return TimeLimiterRegistry.of(
                TimeLimiterConfig.custom().timeoutDuration(Duration.ofMillis(80)).build());
    }

    private IssuerCircuitBreaker closedCircuit() {
        return new IssuerCircuitBreaker(CircuitBreakerRegistry.ofDefaults());
    }

    private AcquirerAuthorizationRequest request() {
        return new AcquirerAuthorizationRequest(
                TX_ID, 10000L, "MAD", "ECOMMERCE",
                new CardData("4000001234567899", 9, 2028, "123"),
                new MerchantData("M-0001", "Boutique", "WEB-01", "5411", "MA"),
                Instant.parse("2026-12-14T10:00:00Z"));
    }

    @Test
    void authorize_success_recordsDurationOnce_andNoTimeout() {
        AuthorizationRoutingService svc = serviceWith(generousRegistry(), closedCircuit());
        when(binRoutingService.resolveIssuer(any())).thenReturn(ISSUER);
        when(journalService.findOrRecordRequest(any(), eq(ISSUER)))
                .thenReturn(new IdempotentJournalResult(journalEntry, false));
        when(issuerClient.authorize(eq(ISSUER), any())).thenReturn(
                new IssuerAuthorizationResponse(TX_ID, "AUTORISEE", null, "A1B2C3",
                        false, null, 10000L, "400000******7899", null, Instant.now()));
        when(journalService.recordResponse(any(), any(), any(), any(), any()))
                .thenReturn(new JournalDecision(TransactionStatus.AUTORISEE, null, "A1B2C3",
                        "400000******7899", 10000L, "MAD", Instant.now()));

        svc.authorize(request());

        Timer timer = registry.find("cartati.payment.operation.duration")
                .tag("operation", "issuer_authorize").timer();
        assertEquals(1, timer.count());
        assertTrue(timer.totalTime(java.util.concurrent.TimeUnit.NANOSECONDS) > 0);

        Counter timeouts = registry.find("cartati.upstream.timeouts")
                .tag("upstream", "issuer-service").tag("operation", "authorize").counter();
        assertEquals(0.0, timeouts.count(), 0.001);
    }

    @Test
    void authorize_timeout_recordsDurationOnce_andIncrementsTimeoutCounterExactlyOnce() {
        AuthorizationRoutingService svc = serviceWith(shortRegistry(), closedCircuit());
        when(binRoutingService.resolveIssuer(any())).thenReturn(ISSUER);
        when(journalService.findOrRecordRequest(any(), eq(ISSUER)))
                .thenReturn(new IdempotentJournalResult(journalEntry, false));
        // Issuer call blocks longer than the 80 ms TimeLimiter — deterministic timeout via sleep.
        when(issuerClient.authorize(eq(ISSUER), any())).thenAnswer(inv -> {
            Thread.sleep(300);
            return null;
        });
        when(issuerClient.reverse(eq(ISSUER), eq(TX_ID), eq("TIMEOUT"))).thenReturn(
                new IssuerOperationResponse(TX_ID, null, "SUCCESS", null, "ANNULEE",
                        null, null, null, Instant.now()));
        when(journalService.recordResponse(eq(TX_ID), eq(TransactionStatus.ANNULEE),
                eq("BANQUE_INDISPONIBLE"), isNull(), any()))
                .thenReturn(new JournalDecision(TransactionStatus.ANNULEE, null, null,
                        "400000******7899", 10000L, "MAD", Instant.now()));

        svc.authorize(request());

        Timer timer = registry.find("cartati.payment.operation.duration")
                .tag("operation", "issuer_authorize").timer();
        assertEquals(1, timer.count());

        Counter timeouts = registry.find("cartati.upstream.timeouts")
                .tag("upstream", "issuer-service").tag("operation", "authorize").counter();
        assertEquals(1.0, timeouts.count(), 0.001);
    }

    @Test
    void authorize_circuitOpen_recordsDuration_andNoTimeout() {
        // Force circuit open by transitioning it directly.
        CircuitBreakerRegistry cbRegistry = CircuitBreakerRegistry.ofDefaults();
        CircuitBreaker cb = cbRegistry.circuitBreaker(ISSUER);
        cb.transitionToOpenState();
        IssuerCircuitBreaker openCircuit = new IssuerCircuitBreaker(cbRegistry);

        AuthorizationRoutingService svc = serviceWith(generousRegistry(), openCircuit);
        when(binRoutingService.resolveIssuer(any())).thenReturn(ISSUER);
        when(journalService.findOrRecordRequest(any(), eq(ISSUER)))
                .thenReturn(new IdempotentJournalResult(journalEntry, false));
        when(journalService.recordResponse(any(), any(), any(), any(), any()))
                .thenReturn(new JournalDecision(TransactionStatus.REFUSEE, "BANQUE_INDISPONIBLE", null,
                        "400000******7899", 10000L, "MAD", Instant.now()));

        svc.authorize(request());

        Timer timer = registry.find("cartati.payment.operation.duration")
                .tag("operation", "issuer_authorize").timer();
        assertEquals(1, timer.count());

        Counter timeouts = registry.find("cartati.upstream.timeouts")
                .tag("upstream", "issuer-service").tag("operation", "authorize").counter();
        assertEquals(0.0, timeouts.count(), 0.001);

        verifyNoInteractions(issuerClient);
    }

    @Test
    void authorize_networkError_recordsDuration_andNoTimeout() {
        AuthorizationRoutingService svc = serviceWith(generousRegistry(), closedCircuit());
        when(binRoutingService.resolveIssuer(any())).thenReturn(ISSUER);
        when(journalService.findOrRecordRequest(any(), eq(ISSUER)))
                .thenReturn(new IdempotentJournalResult(journalEntry, false));
        when(issuerClient.authorize(eq(ISSUER), any()))
                .thenThrow(new ResourceAccessException("connexion refusée"));

        assertThrows(ResourceAccessException.class, () -> svc.authorize(request()));

        Timer timer = registry.find("cartati.payment.operation.duration")
                .tag("operation", "issuer_authorize").timer();
        assertEquals(1, timer.count());

        Counter timeouts = registry.find("cartati.upstream.timeouts")
                .tag("upstream", "issuer-service").tag("operation", "authorize").counter();
        assertEquals(0.0, timeouts.count(), 0.001,
                "ResourceAccessException must never increment the timeout counter");
    }

    // ── Prometheus registry verification ─────────────────────────────────────

    /**
     * Verifies that all three expected metric families are exported to Prometheus format
     * with the correct label names. Uses a real {@link PrometheusMeterRegistry} with
     * {@link TaggedCircuitBreakerMetrics} and {@link TaggedTimeLimiterMetrics} bound directly,
     * matching what the Spring Boot auto-configurations do at runtime.
     */
    @Test
    void prometheusRegistry_exportsAllExpectedMetricFamilies() {
        PrometheusMeterRegistry prometheusRegistry =
                new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);

        // Bind R4J metrics the same way the auto-configurations do.
        CircuitBreakerRegistry cbRegistry = CircuitBreakerRegistry.ofDefaults();
        cbRegistry.circuitBreaker(ISSUER); // ensure the instance exists before binding
        TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(cbRegistry)
                .bindTo(prometheusRegistry);

        TimeLimiterRegistry tlRegistry = TimeLimiterRegistry.of(
                TimeLimiterConfig.custom().timeoutDuration(Duration.ofSeconds(5)).build());
        tlRegistry.timeLimiter("issuer-authorize"); // ensure the instance exists
        TaggedTimeLimiterMetrics.ofTimeLimiterRegistry(tlRegistry)
                .bindTo(prometheusRegistry);

        // Bind custom metrics.
        new PaymentMetrics(prometheusRegistry);

        String scrape = prometheusRegistry.scrape();

        // 1. Circuit breaker state gauge
        assertTrue(scrape.contains("resilience4j_circuitbreaker_state"),
                "resilience4j_circuitbreaker_state must be present");
        assertTrue(scrape.contains("name=\"" + ISSUER + "\""),
                "Circuit breaker name label must be present");
        assertTrue(scrape.contains("state=\"closed\"") || scrape.contains("state="),
                "Circuit breaker state label must be present");

        // 2. TimeLimiter calls counter
        assertTrue(scrape.contains("resilience4j_timelimiter_calls"),
                "resilience4j_timelimiter_calls must be present");
        assertTrue(scrape.contains("name=\"issuer-authorize\""),
                "TimeLimiter name label must be present");
        assertTrue(scrape.contains("kind=\"timeout\"") || scrape.contains("kind="),
                "TimeLimiter kind label must be present");

        // 3. Custom latency timer
        assertTrue(scrape.contains("cartati_payment_operation_duration_seconds"),
                "cartati_payment_operation_duration_seconds must be present");
        assertTrue(scrape.contains("operation=\"issuer_authorize\""),
                "operation label must be present on the duration timer");

        // 4. Custom timeout counter
        assertTrue(scrape.contains("cartati_upstream_timeouts_total"),
                "cartati_upstream_timeouts_total must be present");
        assertTrue(scrape.contains("upstream=\"issuer-service\""),
                "upstream label must be present on the timeout counter");
        assertTrue(scrape.contains("operation=\"authorize\""),
                "operation label must be present on the timeout counter");
    }
}
