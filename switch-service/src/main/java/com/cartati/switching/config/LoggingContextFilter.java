package com.cartati.switching.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.regex.Pattern;

/**
 * Règle commune n° 2 : transactionId (et correlationId de la Gateway) sur chaque ligne de log du switch.
 * Le motif de log les affichait déjà, mais rien ne les renseignait.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class LoggingContextFilter extends OncePerRequestFilter {

    public static final String CORRELATION_ID_HEADER = "X-Correlation-Id";
    public static final String CORRELATION_ID_KEY = "correlationId";
    static final String TRANSACTION_ID_HEADER = "X-Transaction-Id";
    public static final String TRANSACTION_ID_KEY = "transactionId";

    /** Pas de retour à la ligne ni de caractère exotique : une valeur reçue ne peut pas fausser les logs. */
    private static final Pattern SAFE_ID = Pattern.compile("^[A-Za-z0-9._:-]{1,128}$");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            putIfSafe(CORRELATION_ID_KEY, request.getHeader(CORRELATION_ID_HEADER));
            putIfSafe(TRANSACTION_ID_KEY, request.getHeader(TRANSACTION_ID_HEADER));
            chain.doFilter(request, response);
        } finally {
            MDC.remove(CORRELATION_ID_KEY);
            MDC.remove(TRANSACTION_ID_KEY);
        }
    }

    private static void putIfSafe(String key, String value) {
        if (value != null && SAFE_ID.matcher(value).matches()) {
            MDC.put(key, value);
        }
    }
}
