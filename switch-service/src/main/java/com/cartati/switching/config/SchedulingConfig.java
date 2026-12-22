package com.cartati.switching.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Clock;

/** CFL-61 : active les tâches planifiées ; l'horloge est un bean pour pouvoir fixer la date dans les tests. */
@Configuration
@EnableScheduling
public class SchedulingConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
