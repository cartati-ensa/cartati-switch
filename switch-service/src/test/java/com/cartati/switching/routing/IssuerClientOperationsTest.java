package com.cartati.switching.routing;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Forme exacte des demandes d'annulation, de capture et de remboursement envoyées à l'émetteur : mêmes chemins et
 * mêmes corps que les contrats reversal_*, capture_* et refund_* de cartati-issuer/contract-tests.
 */
class IssuerClientOperationsTest {

    private static final UUID TX = UUID.fromString("eeee0001-0000-0000-0000-000000000001");
    private static final UUID REFUND = UUID.fromString("dddd0001-0000-0000-0000-000000000001");

    private MockRestServiceServer server;
    private IssuerClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new IssuerClient(builder);
    }

    @Test
    void reversal() {
        expect("/api/v1/reversals",
                "{\"transactionId\":\"" + TX + "\",\"reason\":\"CANCELLATION\"}", "ANNULEE");
        assertEquals("ANNULEE", client.reverse("issuer-service", TX, "CANCELLATION").transactionStatus());
        server.verify();
    }

    @Test
    void capture() {
        expect("/api/v1/captures", "{\"transactionId\":\"" + TX + "\",\"amountCents\":8000}", "CAPTUREE");
        assertEquals("CAPTUREE", client.capture("issuer-service", TX, 8000L).transactionStatus());
        server.verify();
    }

    @Test
    void refund() {
        expect("/api/v1/refunds", "{\"operationId\":\"" + REFUND + "\",\"transactionId\":\"" + TX
                + "\",\"amountCents\":3000}", "CAPTUREE");
        assertEquals("CAPTUREE", client.refund("issuer-service", TX, REFUND, 3000L).transactionStatus());
        server.verify();
    }

    private void expect(String path, String body, String transactionStatus) {
        server.expect(requestTo("http://issuer-service" + path))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Transaction-Id", TX.toString()))
                .andExpect(content().json(body, true))
                .andRespond(withSuccess("{\"transactionId\":\"" + TX + "\",\"result\":\"SUCCESS\","
                        + "\"transactionStatus\":\"" + transactionStatus + "\","
                        + "\"respondedAt\":\"2026-12-14T10:15:31Z\"}", MediaType.APPLICATION_JSON));
    }
}
