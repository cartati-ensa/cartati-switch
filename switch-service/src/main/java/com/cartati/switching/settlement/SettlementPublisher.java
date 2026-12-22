package com.cartati.switching.settlement;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** CFL-61 : envoie un fichier dans Kafka (contracts/kafka-topics.md) : 1 message = 1 fichier. */
@Component
public class SettlementPublisher {

    static final String FILE_NAME_HEADER = "fileName";
    private static final long CONFIRMATION_TIMEOUT_SECONDS = 30;

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final String topic;

    public SettlementPublisher(
            KafkaTemplate<String, String> kafkaTemplate,
            @Value("${cartati.switch.settlement.topic:cartati.settlement}") String topic
    ) {
        this.kafkaTemplate = kafkaTemplate;
        this.topic = topic;
    }

    /** Attend la confirmation de Kafka : sans elle, le fichier ne doit pas être considéré comme envoyé. */
    public void publish(SettlementFile file) throws Exception {
        ProducerRecord<String, String> message =
                new ProducerRecord<>(topic, file.getIssuerId(), file.getContent());
        message.headers().add(FILE_NAME_HEADER, file.fileName().getBytes(StandardCharsets.UTF_8));
        kafkaTemplate.send(message).get(CONFIRMATION_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }
}
