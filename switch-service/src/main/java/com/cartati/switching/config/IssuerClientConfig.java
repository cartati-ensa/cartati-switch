package com.cartati.switching.config;

import org.springframework.boot.autoconfigure.web.client.RestClientBuilderConfigurer;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

@Configuration
public class IssuerClientConfig {

    @Bean
    @LoadBalanced
    public RestClient.Builder issuerRestClientBuilder(RestClientBuilderConfigurer configurer) {
        // On applique les HttpMessageConverters configures par Spring Boot (ObjectMapper partage :
        // JavaTimeModule + WRITE_DATES_AS_TIMESTAMPS=false) -> dates serialisees en ISO-8601 UTC,
        // conformement au contrat B -> C. @LoadBalanced et l'ordre des convertisseurs sont preserves.
        return configurer.configure(RestClient.builder());
    }
}
