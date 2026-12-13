package com.cartati.switching;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Switch : routage BIN, journal, idempotence, timeout/reversal, circuit breaker, anti-fraude, compensation. */
@SpringBootApplication
public class SwitchServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(SwitchServiceApplication.class, args);
    }
}
