package com.cartati.switching.notification;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PaymentEventPublisherTest {

    private static final UUID TRANSACTION = UUID.randomUUID();

    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private final ObjectMapper mapper = new ObjectMapper()
            .registerModule(new JavaTimeModule()).disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private final PaymentEventPublisher publisher = new PaymentEventPublisher(kafka, mapper, "cartati.notifications");

    @AfterEach
    void stop() {
        publisher.stop();
    }

    private static PaymentEvent refund(UUID refundId) {
        return PaymentEvent.ofRefund(TRANSACTION, refundId, 5000, "MAD", Instant.parse("2026-12-30T10:15:31Z"));
    }

    @Test
    void sendsTheEventDescribedInTheContract() throws Exception {
        when(kafka.send(anyString(), anyString(), anyString())).thenReturn(new CompletableFuture<>());
        UUID refundId = UUID.randomUUID();

        publisher.publish(refund(refundId));

        ArgumentCaptor<String> value = ArgumentCaptor.forClass(String.class);
        verify(kafka, timeout(2000)).send(eq("cartati.notifications"), eq(TRANSACTION.toString()), value.capture());
        JsonNode json = mapper.readTree(value.getValue());
        assertEquals(refundId + ":REMBOURSEMENT", json.get("eventId").asText());
        assertEquals("REMBOURSEMENT", json.get("type").asText());
        assertEquals(TRANSACTION.toString(), json.get("transactionId").asText());
        assertEquals(5000, json.get("amount").asLong());
        assertEquals("2026-12-30T10:15:31Z", json.get("occurredAt").asText());
    }

    /** Kafka arrêté : l'envoi reste bloqué, mais le paiement qui a publié l'événement continue tout de suite. */
    @Test
    void aBlockedKafkaNeverDelaysThePayment() {
        CountDownLatch kafkaBack = new CountDownLatch(1);
        when(kafka.send(anyString(), anyString(), anyString())).thenAnswer(call -> {
            kafkaBack.await();
            throw new IllegalStateException("Kafka arrêté");
        });
        try {
            assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
                for (int i = 0; i < 1000; i++) {
                    publisher.publish(refund(UUID.randomUUID()));
                }
            });
        } finally {
            kafkaBack.countDown();
        }
    }
}
