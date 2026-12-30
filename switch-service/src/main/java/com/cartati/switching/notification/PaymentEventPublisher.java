package com.cartati.switching.notification;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * CFL-30 : envoie les notifications dans Kafka, sans jamais retarder ni faire échouer un paiement.
 * <ul>
 *   <li>après la validation en base : un paiement annulé par une erreur n'est pas annoncé ;</li>
 *   <li>sur un autre thread : si Kafka est arrêté, l'envoi attend jusqu'à 10 s, le client non ;</li>
 *   <li>file bornée : au-delà, la notification est perdue. Le paiement reste visible dans l'application.</li>
 * </ul>
 */
@Component
@ConditionalOnProperty(name = "cartati.switch.notifications.enabled", matchIfMissing = true)
public class PaymentEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(PaymentEventPublisher.class);
    private static final int MAX_WAITING = 500;

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;
    private final String topic;
    private final ThreadPoolExecutor sender;

    public PaymentEventPublisher(
            KafkaTemplate<String, String> kafkaTemplate,
            ObjectMapper objectMapper,
            @Value("${cartati.switch.notifications.topic:cartati.notifications}") String topic) {
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
        this.topic = topic;
        // Un seul thread : les notifications d'un paiement partent dans l'ordre
        this.sender = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(MAX_WAITING),
                Thread.ofPlatform().daemon().name("notifications").factory(),
                (task, executor) -> log.warn("Trop de notifications en attente : une notification est perdue"));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void publish(PaymentEvent event) {
        sender.execute(() -> send(event));
    }

    private void send(PaymentEvent event) {
        try {
            kafkaTemplate.send(topic, event.transactionId().toString(), objectMapper.writeValueAsString(event))
                    .whenComplete((sent, failure) -> {
                        if (failure != null) {
                            logLost(event, failure);
                        }
                    });
        } catch (JsonProcessingException | RuntimeException failure) {
            logLost(event, failure);
        }
    }

    private static void logLost(PaymentEvent event, Throwable failure) {
        log.warn("[transactionId={}] Notification {} non envoyée : {}",
                event.transactionId(), event.type(), failure.getClass().getSimpleName());
    }

    @PreDestroy
    void stop() {
        sender.shutdown();
    }
}
