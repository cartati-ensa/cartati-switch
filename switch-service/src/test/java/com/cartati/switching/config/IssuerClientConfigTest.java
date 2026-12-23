package com.cartati.switching.config;

import com.cartati.switching.routing.IssuerClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.web.client.ResourceAccessException;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest
class IssuerClientConfigTest {

    @Autowired private IssuerClient issuerClient;

    /** Eureka est coupé dans les tests : aucune banque n'est enregistrée. */
    @Test
    void missingBankIsAnOutageNotAnInvalidRequest() {
        assertThrows(ResourceAccessException.class,
                () -> issuerClient.getState("issuer-service", UUID.randomUUID()));
    }
}
