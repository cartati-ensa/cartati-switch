package com.cartati.switching.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PanMaskerTest {

    @Test
    void shouldKeepFirstSixAndLastFourDigits() {
        assertEquals("497010******7890", PanMasker.mask("4970101234567890"));
    }

    @Test
    void shouldReturnNullWhenPanIsMissing() {
        assertNull(PanMasker.mask(null));
        assertNull(PanMasker.mask("   "));
    }

    @Test
    void shouldHideEverythingWhenPanIsTooShort() {
        assertEquals("********", PanMasker.mask("12345678"));
    }

    @Test
    void shouldExtractBin() {
        assertEquals("497010", PanMasker.bin("4970101234567890"));
    }

    @Test
    void shouldReturnNullBinWhenPanIsMissingOrTooShort() {
        assertNull(PanMasker.bin(null));
        assertNull(PanMasker.bin("1234"));
    }
}