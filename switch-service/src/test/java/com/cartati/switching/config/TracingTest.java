package com.cartati.switching.config;

import brave.handler.MutableSpan;
import brave.handler.SpanHandler;
import brave.propagation.TraceContext;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CFL-63 : un paiement réel à travers le switch, avec une fausse banque HTTP. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:tracing;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        // Le application.yml des tests remplace le vrai : table BIN et timeout redonnés ici
        "cartati.switch.routing.bin-to-issuer[400000]=issuer-service",
        "resilience4j.timelimiter.instances.issuer-authorize.timeout-duration=5s",
        // Personne n'écoute ici : prouve aussi qu'un Zipkin arrêté ne bloque pas les paiements
        "management.zipkin.tracing.endpoint=http://localhost:1/api/v2/spans"})
@AutoConfigureObservability
@Import(TracingTest.RecordSpans.class)
class TracingTest {

    private static final String PAN = "4000001234567890";
    private static final String TRACE_FROM_A = "0af7651916cd43dd8448eb211c80319c";

    private static final Queue<MutableSpan> SPANS = new ConcurrentLinkedQueue<>();
    private static final Queue<String> TRACEPARENTS_SEEN_BY_BANK = new ConcurrentLinkedQueue<>();
    private static final HttpServer BANK = startBank();

    @LocalServerPort private int port;
    private final HttpClient http = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void bankAddress(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.discovery.client.simple.instances.issuer-service[0].uri",
                () -> "http://localhost:" + BANK.getAddress().getPort());
    }

    @AfterAll
    static void stopBank() {
        BANK.stop(0);
    }

    @BeforeEach
    void reset() {
        SPANS.clear();
        TRACEPARENTS_SEEN_BY_BANK.clear();
    }

    @Test
    void authorizationKeepsTheTraceFromAToC() throws Exception {
        String transactionId = UUID.randomUUID().toString();

        HttpResponse<String> response = authorize(transactionId);

        assertEquals(200, response.statusCode(), response.body());
        assertTrue(response.body().contains("AUTORISEE"), response.body());
        assertEquals(1, TRACEPARENTS_SEEN_BY_BANK.size());
        assertTrue(TRACEPARENTS_SEEN_BY_BANK.peek().contains(TRACE_FROM_A), TRACEPARENTS_SEEN_BY_BANK.toString());
        assertSpansTagged(transactionId);
    }

    @Test
    void stateReadIsTaggedWithoutTheHeader() throws Exception {
        String transactionId = UUID.randomUUID().toString();
        authorize(transactionId);
        awaitSpans(2);
        reset();

        HttpResponse<String> response = send(request("/" + transactionId).GET());

        assertEquals(200, response.statusCode(), response.body());
        assertSpansTagged(transactionId);
    }

    @Test
    void noCardDataInTheTrace() throws Exception {
        authorize(UUID.randomUUID().toString());

        for (MutableSpan span : awaitSpans(2)) {
            assertFalse(span.toString().contains(PAN), span.toString());
        }
    }

    @Test
    void healthChecksAreNotTraced() throws Exception {
        send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health")).GET());
        authorize(UUID.randomUUID().toString());

        assertEquals(2, awaitSpans(2).size());
    }

    /** Une requête reçue de A et une envoyée à C, dans la même trace et avec le même tag. */
    private static void assertSpansTagged(String transactionId) throws InterruptedException {
        List<MutableSpan> spans = awaitSpans(2);
        assertEquals(2, spans.size(), spans.toString());
        for (MutableSpan span : spans) {
            assertEquals(TRACE_FROM_A, span.traceId());
            assertEquals(transactionId, span.tag("transactionId"), span.toString());
        }
    }

    /** La réponse part vers le client juste avant la fin du span du serveur. */
    private static List<MutableSpan> awaitSpans(int expected) throws InterruptedException {
        for (int i = 0; i < 100 && SPANS.size() < expected; i++) {
            Thread.sleep(50);
        }
        return List.copyOf(SPANS);
    }

    private HttpResponse<String> authorize(String transactionId) throws Exception {
        String body = """
                {"transactionId":"%s","amount":12550,"currency":"MAD","channel":"POS",
                 "card":{"pan":"%s","expiryMonth":12,"expiryYear":2029,"cvv":"123"},
                 "merchant":{"merchantId":"M-0001","terminalId":"TPE-01","country":"MA"},
                 "requestedAt":"2026-12-24T10:15:30Z"}""".formatted(transactionId, PAN);
        return send(request("")
                .header("X-Transaction-Id", transactionId)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/authorizations" + path))
                .timeout(Duration.ofSeconds(20))
                .header("traceparent", "00-" + TRACE_FROM_A + "-b7ad6b7169203331-01");
    }

    private static HttpServer startBank() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/", exchange -> {
                TRACEPARENTS_SEEN_BY_BANK.add(String.valueOf(exchange.getRequestHeaders().getFirst("traceparent")));
                exchange.getRequestBody().readAllBytes();
                byte[] body = """
                        {"transactionId":"%s","status":"AUTORISEE","authorizationCode":"A1B2C3","otpRequired":false,
                         "respondedAt":"2026-12-24T10:15:31Z"}"""
                        .formatted(exchange.getRequestHeaders().getFirst("X-Transaction-Id"))
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @TestConfiguration
    static class RecordSpans {

        @Bean
        SpanHandler recordSpans() {
            return new SpanHandler() {
                @Override
                public boolean end(TraceContext context, MutableSpan span, Cause cause) {
                    SPANS.add(new MutableSpan(span));
                    return true;
                }
            };
        }
    }
}
