package com.cartati.switching.routing;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BinRoutingServiceTest {

    private BinRoutingService routingService;

    @BeforeEach
    void setUp() {
        BinRoutingProperties properties = new BinRoutingProperties();
        properties.setBinToIssuer(Map.of("400000", "issuer-service"));

        routingService = new BinRoutingService(properties);
    }

    @Test
    void shouldExtractFirstSixDigitsOfPan() {
        assertEquals("400000", routingService.extractBin("4000001234567890"));
    }

    @Test
    void shouldResolveConfiguredIssuer() {
        assertEquals("issuer-service",
                routingService.resolveIssuer("4000001234567890"));
    }

    @Test
    void shouldRejectUnknownBin() {
        assertThrows(UnknownBinException.class,
                () -> routingService.resolveIssuer("5000001234567890"));
    }

    @Test
    void shouldRejectInvalidPanLength() {
        assertThrows(IllegalArgumentException.class,
                () -> routingService.extractBin("400000123"));
    }

    @Test
    void shouldRejectPanContainingLetters() {
        assertThrows(IllegalArgumentException.class,
                () -> routingService.extractBin("40000A1234567890"));
    }

    @Test
    void shouldRejectNullPan() {
        assertThrows(IllegalArgumentException.class,
                () -> routingService.extractBin(null));
    }
}
