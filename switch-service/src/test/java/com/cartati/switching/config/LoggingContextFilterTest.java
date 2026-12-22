package com.cartati.switching.config;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class LoggingContextFilterTest {

    private final LoggingContextFilter filter = new LoggingContextFilter();

    @Test
    void idsAreInTheLogContextDuringTheRequestOnly() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/authorizations/x");
        request.addHeader("X-Transaction-Id", "11111111-1111-1111-1111-111111111111");
        request.addHeader("X-Correlation-Id", "corr-42");

        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
            assertEquals("11111111-1111-1111-1111-111111111111", MDC.get("transactionId"));
            assertEquals("corr-42", MDC.get("correlationId"));
        });

        assertNull(MDC.get("transactionId"));
        assertNull(MDC.get("correlationId"));
    }

    @Test
    void unsafeValuesAreIgnored() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/authorizations/x");
        request.addHeader("X-Correlation-Id", "a b\nFAUX LOG");

        filter.doFilter(request, new MockHttpServletResponse(),
                (req, res) -> assertNull(MDC.get("correlationId")));
    }
}
