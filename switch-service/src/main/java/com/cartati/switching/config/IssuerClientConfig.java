package com.cartati.switching.config;

import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

@Configuration
public class IssuerClientConfig {

    @Bean
    @LoadBalanced
    public RestClient.Builder issuerRestClientBuilder() {
        return RestClient.builder();
    }
}
