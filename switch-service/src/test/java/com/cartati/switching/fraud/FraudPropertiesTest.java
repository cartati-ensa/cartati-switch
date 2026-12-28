package com.cartati.switching.fraud;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** CFL-44 : les seuils se changent par configuration, et une valeur absurde empêche le démarrage. */
class FraudPropertiesTest {

    @Test
    void thresholds_areConfigurable() {
        contextRunner().withPropertyValues(
                "cartati.switch.fraud.max-payments=3",
                "cartati.switch.fraud.window=5m",
                "cartati.switch.fraud.max-amount-cents=500",
                "cartati.switch.fraud.score.threshold=60",
                "cartati.switch.fraud.score.recent=2m",
                "cartati.switch.fraud.allowed-countries=FR,ES").run(context -> {
            FraudProperties configured = context.getBean(FraudProperties.class);
            assertEquals(3, configured.getMaxPayments());
            assertEquals(Duration.ofMinutes(5), configured.getWindow());
            assertEquals(500L, configured.getMaxAmountCents());
            assertEquals(60, configured.getScore().getThreshold());
            assertEquals(Duration.ofMinutes(2), configured.getScore().getRecent());
            assertEquals(20, configured.getScore().getRefusalPoints()); // non précisé : valeur par défaut
            assertEquals(List.of("FR", "ES"), configured.getAllowedCountries());
        });
    }

    @Test
    void absurdThreshold_preventsStartup() {
        contextRunner().withPropertyValues("cartati.switch.fraud.max-amount-cents=0")
                .run(context -> assertNotNull(context.getStartupFailure()));
        contextRunner().withPropertyValues("cartati.switch.fraud.score.threshold=0")
                .run(context -> assertNotNull(context.getStartupFailure()));
    }

    private static ApplicationContextRunner contextRunner() {
        return new ApplicationContextRunner().withUserConfiguration(PropertiesConfig.class);
    }

    @Configuration
    @EnableConfigurationProperties(FraudProperties.class)
    static class PropertiesConfig {
    }
}
