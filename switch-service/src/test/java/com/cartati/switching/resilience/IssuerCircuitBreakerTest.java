package com.cartati.switching.resilience;

import com.cartati.switching.journal.TransactionJournalEntry;
import com.cartati.switching.journal.TransactionJournalService;
import com.cartati.switching.journal.TransactionStatus;
import com.cartati.switching.routing.AcquirerAuthorizationRequest;
import com.cartati.switching.routing.AcquirerAuthorizationRequest.CardData;
import com.cartati.switching.routing.AcquirerAuthorizationRequest.MerchantData;
import com.cartati.switching.routing.AcquirerAuthorizationResponse;
import com.cartati.switching.routing.AuthorizationRoutingService;
import com.cartati.switching.routing.IssuerAuthorizationRequest;
import com.cartati.switching.routing.IssuerAuthorizationResponse;
import com.cartati.switching.routing.IssuerClient;
import com.cartati.switching.routing.IssuerOperationResponse;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * CFL-42, avec les vrais seuils : le application.yml de test masque le vrai, on charge donc les deux
 * (le second complète le premier). Seul le timeout est raccourci pour aller vite.
 */
@SpringBootTest(properties = {
        "spring.config.location=file:src/main/resources/application.yml,file:src/test/resources/application.yml",
        "resilience4j.timelimiter.instances.issuer-authorize.timeout-duration=300ms",
        // CFL-44 : cette classe fait plus de 10 paiements par minute avec la même carte
        "cartati.switch.fraud.max-payments=1000",
        // CFL-75 : et plus de 5 refus de la banque, ce qui arrêterait la carte avant le disjoncteur
        "cartati.switch.fraud.score.threshold=10000"
})
class IssuerCircuitBreakerTest {

    private static final String ISSUER = "issuer-service";

    @Autowired private AuthorizationRoutingService routingService;
    @Autowired private TransactionJournalService journalService;
    @Autowired private CircuitBreakerRegistry registry;
    @MockBean private IssuerClient issuerClient;

    private CircuitBreaker circuit;

    @BeforeEach
    void closeCircuit() {
        circuit = registry.circuitBreaker(ISSUER);
        circuit.reset();
    }

    @Test
    void repeatedFailuresOpenTheCircuitAndTheNextPaymentIsRefusedWithoutCallingTheBank() {
        bankIsUnreachable();
        for (int i = 0; i < 5; i++) {
            assertThrows(ResourceAccessException.class, () -> pay(UUID.randomUUID()));
        }
        assertEquals(CircuitBreaker.State.OPEN, circuit.getState());

        UUID refused = UUID.randomUUID();
        AcquirerAuthorizationResponse response = pay(refused);

        assertEquals("REFUSEE", response.status());
        assertEquals("BANQUE_INDISPONIBLE", response.declineCode());
        assertEquals("400000******7899", response.maskedPan());
        TransactionJournalEntry entry = journalService.findByTransactionId(refused).orElseThrow();
        assertEquals(TransactionStatus.REFUSEE, entry.getStatus());
        assertEquals("BANQUE_INDISPONIBLE", entry.getDeclineCode());
        verify(issuerClient, times(5)).authorize(eq(ISSUER), any());
        verify(issuerClient, never()).reverse(any(), any(), any());

        // Même demande renvoyée, ou état relu : la réponse conservée, toujours sans appeler la banque.
        assertEquals("REFUSEE", pay(refused).status());
        assertEquals("BANQUE_INDISPONIBLE", routingService.getState(refused).declineCode());
        verify(issuerClient, times(5)).authorize(eq(ISSUER), any());
        verify(issuerClient, never()).getState(any(), any());
    }

    /** Un timeout reste annulé par un reversal (CFL-41), et compte comme une panne. */
    @Test
    void timeoutsAreReversedAndOpenTheCircuit() {
        doAnswer(call -> {
            Thread.sleep(5_000);
            return null;
        }).when(issuerClient).authorize(eq(ISSUER), any());
        doReturn(new IssuerOperationResponse(null, null, "SUCCESS", null, "ANNULEE", null, null, null, Instant.now()))
                .when(issuerClient).reverse(eq(ISSUER), any(), eq("TIMEOUT"));

        for (int i = 0; i < 5; i++) {
            assertEquals("ANNULEE", pay(UUID.randomUUID()).status());
        }

        assertEquals(CircuitBreaker.State.OPEN, circuit.getState());
        verify(issuerClient, times(5)).reverse(eq(ISSUER), any(), eq("TIMEOUT"));
    }

    @Test
    void serverErrorsAreFailures() {
        doThrow(new HttpServerErrorException(HttpStatus.SERVICE_UNAVAILABLE))
                .doThrow(new HttpServerErrorException(HttpStatus.INTERNAL_SERVER_ERROR))
                .when(issuerClient).authorize(eq(ISSUER), any());
        for (int i = 0; i < 5; i++) {
            assertThrows(RuntimeException.class, () -> pay(UUID.randomUUID()));
        }
        assertEquals(CircuitBreaker.State.OPEN, circuit.getState());
    }

    /** Carte refusée ou demande rejetée (4xx) : la banque a répondu, elle n'est pas en panne. */
    @Test
    void refusalsAndClientErrorsKeepTheCircuitClosed() {
        bankAnswers("REFUSEE", "SOLDE_INSUFFISANT");
        for (int i = 0; i < 5; i++) {
            assertEquals("SOLDE_INSUFFISANT", pay(UUID.randomUUID()).declineCode());
        }
        doThrow(new HttpClientErrorException(HttpStatus.BAD_REQUEST))
                .when(issuerClient).authorize(eq(ISSUER), any());
        for (int i = 0; i < 5; i++) {
            assertThrows(HttpClientErrorException.class, () -> pay(UUID.randomUUID()));
        }
        assertEquals(CircuitBreaker.State.CLOSED, circuit.getState());
    }

    @Test
    void trialPaymentClosesTheCircuitWhenTheBankIsBack() {
        circuit.transitionToOpenState();
        circuit.transitionToHalfOpenState();
        bankAnswers("AUTORISEE", null);

        assertEquals("AUTORISEE", pay(UUID.randomUUID()).status());

        assertEquals(CircuitBreaker.State.CLOSED, circuit.getState());
    }

    @Test
    void failedTrialPaymentReopensTheCircuit() {
        circuit.transitionToOpenState();
        circuit.transitionToHalfOpenState();
        bankIsUnreachable();

        assertThrows(ResourceAccessException.class, () -> pay(UUID.randomUUID()));

        assertEquals(CircuitBreaker.State.OPEN, circuit.getState());
    }

    private void bankIsUnreachable() {
        doThrow(new ResourceAccessException("connexion refusée")).when(issuerClient).authorize(eq(ISSUER), any());
    }

    private void bankAnswers(String status, String declineCode) {
        doAnswer(call -> {
            IssuerAuthorizationRequest request = call.getArgument(1);
            return new IssuerAuthorizationResponse(request.transactionId(), status, declineCode,
                    declineCode == null ? "A1B2C3" : null, false, null, 12550L, "400000******7899", null,
                    Instant.now());
        }).when(issuerClient).authorize(eq(ISSUER), any());
    }

    private AcquirerAuthorizationResponse pay(UUID transactionId) {
        return routingService.authorize(new AcquirerAuthorizationRequest(transactionId, 12550L, "MAD", "ECOMMERCE",
                new CardData("4000001234567899", 9, 2028, "123"),
                new MerchantData("M-0001", "Boutique", "WEB-01", "5411", "MA"),
                Instant.parse("2026-12-23T10:15:30Z")));
    }
}
