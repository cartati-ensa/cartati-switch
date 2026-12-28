package com.cartati.switching.routing;

import com.cartati.switching.admin.FaultMode;
import com.cartati.switching.admin.FaultModeHolder;
import com.cartati.switching.fraud.FraudDetectionService;
import com.cartati.switching.journal.JournalDecision;
import com.cartati.switching.journal.TransactionJournalEntry;
import com.cartati.switching.journal.TransactionJournalService;
import com.cartati.switching.journal.TransactionJournalService.IdempotentJournalResult;
import com.cartati.switching.journal.TransactionStatus;
import com.cartati.switching.metrics.PaymentMetrics;
import com.cartati.switching.resilience.IssuerCircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthorizationRoutingServiceCfl69Test {

    private static final UUID TX_ID    = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID REFUND_ID = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
    private static final String ISSUER  = "issuer-service";

    @Mock private BinRoutingService binRoutingService;
    @Mock private IssuerClient issuerClient;
    @Mock private TokenClient tokenClient;
    @Mock private TransactionJournalService journalService;
    @Mock private FraudDetectionService fraudDetection;

    /** TimeLimiterRegistry avec timeout généreux (10 s) pour les tests nominaux. */
    private TimeLimiterRegistry timeLimiterRegistry;
    private AuthorizationRoutingService routingService;

    private TransactionJournalEntry journalEntry;

    @BeforeEach
    void setUp() {
        timeLimiterRegistry = TimeLimiterRegistry.of(
                TimeLimiterConfig.custom().timeoutDuration(Duration.ofSeconds(10)).build());
        routingService = new AuthorizationRoutingService(
                binRoutingService, issuerClient, tokenClient, journalService, timeLimiterRegistry,
                closedCircuit(), new FaultModeHolder(), fraudDetection, nopMetrics());

        journalEntry = TransactionJournalEntry.newRequest(
                TX_ID, 12550L, "MAD", "ECOMMERCE",
                "497010", "497010******7890",
                "M-0001", "WEB-01", ISSUER,
                Instant.parse("2026-12-14T10:15:30Z"),
                Instant.parse("2026-12-14T10:15:30Z")
        );
    }

    /** Disjoncteur neuf : il reste fermé, ces tests ne font jamais assez d'appels pour l'ouvrir. */
    private static IssuerCircuitBreaker closedCircuit() {
        return new IssuerCircuitBreaker(CircuitBreakerRegistry.ofDefaults());
    }

    private static PaymentMetrics nopMetrics() {
        return new PaymentMetrics(new SimpleMeterRegistry());
    }

    // ── cancel ────────────────────────────────────────────────────────────────

    @Test
    void cancel_nominal_returnsAnnulee() {
        when(journalService.findByTransactionId(TX_ID)).thenReturn(Optional.of(journalEntry));
        IssuerOperationResponse issuerResp = new IssuerOperationResponse(
                TX_ID, null, "SUCCESS", null, "ANNULEE",
                null, null, "Annulation OK", Instant.parse("2026-12-14T10:15:35Z"));
        when(issuerClient.reverse(eq(ISSUER), eq(TX_ID), eq("CANCELLATION"))).thenReturn(issuerResp);
        when(journalService.recordResponse(eq(TX_ID), eq(TransactionStatus.ANNULEE), isNull(), isNull(), any()))
                .thenReturn(new JournalDecision(TransactionStatus.ANNULEE, null, null,
                        "497010******7890", 12550L, "MAD", issuerResp.respondedAt()));

        AcquirerAuthorizationResponse response = routingService.cancel(TX_ID, "MERCHANT_CANCEL");

        assertEquals("ANNULEE", response.status());
        assertEquals(TX_ID, response.transactionId());
        assertEquals("497010******7890", response.maskedPan());
        verify(issuerClient).reverse(ISSUER, TX_ID, "CANCELLATION");
    }

    @Test
    void cancel_acquirerTimeout_sendsTimeoutReasonToIssuer() {
        when(journalService.findByTransactionId(TX_ID)).thenReturn(Optional.of(journalEntry));
        IssuerOperationResponse issuerResp = new IssuerOperationResponse(
                TX_ID, null, "SUCCESS", null, "ANNULEE",
                null, null, null, Instant.now());
        when(issuerClient.reverse(eq(ISSUER), eq(TX_ID), eq("TIMEOUT"))).thenReturn(issuerResp);
        when(journalService.recordResponse(any(), any(), any(), any(), any()))
                .thenReturn(new JournalDecision(TransactionStatus.ANNULEE, null, null,
                        "497010******7890", 12550L, "MAD", issuerResp.respondedAt()));

        routingService.cancel(TX_ID, "ACQUIRER_TIMEOUT");

        verify(issuerClient).reverse(ISSUER, TX_ID, "TIMEOUT");
    }

    @Test
    void cancel_unknownTransaction_throwsUnknownTransactionException() {
        when(journalService.findByTransactionId(TX_ID)).thenReturn(Optional.empty());

        assertThrows(UnknownTransactionException.class,
                () -> routingService.cancel(TX_ID, "MERCHANT_CANCEL"));
        verifyNoInteractions(issuerClient);
    }

    // ── capture ───────────────────────────────────────────────────────────────

    @Test
    void capture_nominal_returnsCapturee() {
        when(journalService.findByTransactionId(TX_ID)).thenReturn(Optional.of(journalEntry));
        IssuerOperationResponse issuerResp = new IssuerOperationResponse(
                TX_ID, null, "SUCCESS", null, "CAPTUREE",
                12550L, null, "Capture OK", Instant.parse("2026-12-14T10:15:36Z"));
        when(issuerClient.capture(eq(ISSUER), eq(TX_ID), eq(12550L))).thenReturn(issuerResp);

        AcquirerAuthorizationResponse response = routingService.capture(TX_ID, 12550L);

        assertEquals("CAPTUREE", response.status());
        assertEquals(12550L, response.capturedAmount());
        verify(issuerClient).capture(ISSUER, TX_ID, 12550L);
        verify(journalService).recordCapture(
                TX_ID, TransactionStatus.CAPTUREE, 12550L, Instant.parse("2026-12-14T10:15:36Z"));
    }

    /** CFL-61 : une capture non acceptée ne doit jamais entrer dans le fichier de compensation. */
    @Test
    void capture_issuerFailed_isNotAMovement() {
        when(journalService.findByTransactionId(TX_ID)).thenReturn(Optional.of(journalEntry));
        when(issuerClient.capture(ISSUER, TX_ID, 12550L)).thenReturn(new IssuerOperationResponse(
                TX_ID, null, "FAILED", null, "AUTORISEE",
                null, null, null, Instant.parse("2026-12-14T10:15:36Z")));

        routingService.capture(TX_ID, 12550L);

        verify(journalService).recordResponse(
                TX_ID, TransactionStatus.AUTORISEE, null, null, Instant.parse("2026-12-14T10:15:36Z"));
        verify(journalService, never()).recordCapture(any(), any(), anyLong(), any());
    }

    @Test
    void capture_unknownTransaction_throwsUnknownTransactionException() {
        when(journalService.findByTransactionId(TX_ID)).thenReturn(Optional.empty());

        assertThrows(UnknownTransactionException.class,
                () -> routingService.capture(TX_ID, 12550L));
        verifyNoInteractions(issuerClient);
    }

    // ── refund ────────────────────────────────────────────────────────────────

    @Test
    void refund_nominal_returnsAccepte() {
        when(journalService.findByTransactionId(TX_ID)).thenReturn(Optional.of(journalEntry));
        // Deuxième remboursement : 5000 demandés, 12550 remboursés au total.
        IssuerOperationResponse issuerResp = new IssuerOperationResponse(
                TX_ID, REFUND_ID, "SUCCESS", null, "REMBOURSEE",
                null, 12550L, "Remboursement OK", Instant.parse("2026-12-14T10:15:37Z"));
        when(issuerClient.refund(eq(ISSUER), eq(TX_ID), eq(REFUND_ID), eq(5000L))).thenReturn(issuerResp);

        RefundResponse response = routingService.refund(TX_ID, REFUND_ID, 5000L);

        assertEquals("ACCEPTE", response.refundStatus());
        assertEquals(REFUND_ID, response.refundId());
        assertEquals(5000L, response.amount());
        assertEquals(12550L, response.refundedAmount());
        assertEquals("REMBOURSEE", response.transactionStatus());
        verify(issuerClient).refund(ISSUER, TX_ID, REFUND_ID, 5000L);
        // CFL-61 : le mouvement porte le montant de ce remboursement, pas le cumul.
        verify(journalService).recordRefund(TX_ID, REFUND_ID, TransactionStatus.REMBOURSEE, 5000L,
                Instant.parse("2026-12-14T10:15:37Z"));
    }

    @Test
    void refund_issuerFailed_returnsRefuse() {
        when(journalService.findByTransactionId(TX_ID)).thenReturn(Optional.of(journalEntry));
        IssuerOperationResponse issuerResp = new IssuerOperationResponse(
                TX_ID, REFUND_ID, "FAILED", "SOLDE_INSUFFISANT", "CAPTUREE",
                null, null, null, Instant.now());
        when(issuerClient.refund(any(), any(), any(), anyLong())).thenReturn(issuerResp);
        when(journalService.recordResponse(any(), any(), any(), any(), any()))
                .thenReturn(new JournalDecision(TransactionStatus.CAPTUREE, "SOLDE_INSUFFISANT", null,
                        "497010******7890", 12550L, "MAD", issuerResp.respondedAt()));

        RefundResponse response = routingService.refund(TX_ID, REFUND_ID, 5000L);

        assertEquals("REFUSE", response.refundStatus());
        assertEquals("SOLDE_INSUFFISANT", response.declineCode());
        verify(journalService, never()).recordRefund(any(), any(), any(), anyLong(), any());
    }

    @Test
    void refund_unknownTransaction_throwsUnknownTransactionException() {
        when(journalService.findByTransactionId(TX_ID)).thenReturn(Optional.empty());

        assertThrows(UnknownTransactionException.class,
                () -> routingService.refund(TX_ID, REFUND_ID, 5000L));
        verifyNoInteractions(issuerClient);
    }

    // ── CFL-40 : idempotence authorize ────────────────────────────────────────

    private AcquirerAuthorizationRequest authorizeRequest() {
        return new AcquirerAuthorizationRequest(
                TX_ID, 12550L, "MAD", "ECOMMERCE",
                new AcquirerAuthorizationRequest.CardData("4970101234567890", 9, 2028, "123"),
                new AcquirerAuthorizationRequest.MerchantData("M-0001", "Boutique", "WEB-01", "5411", "MA"),
                Instant.parse("2026-12-14T10:15:30Z")
        );
    }

    @Test
    void authorize_duplicate_doesNotCallIssuer() {
        when(binRoutingService.resolveIssuer(any())).thenReturn(ISSUER);
        when(journalService.findOrRecordRequest(any(), eq(ISSUER)))
                .thenReturn(new IdempotentJournalResult(journalEntry, true));

        routingService.authorize(authorizeRequest());

        verifyNoInteractions(issuerClient);
    }

    @Test
    void authorize_duplicate_returnsSameStatusAsJournal() {
        journalEntry.applyResponse(TransactionStatus.AUTORISEE, null, "A1B2C3",
                Instant.parse("2026-12-14T10:15:31Z"));
        when(binRoutingService.resolveIssuer(any())).thenReturn(ISSUER);
        when(journalService.findOrRecordRequest(any(), eq(ISSUER)))
                .thenReturn(new IdempotentJournalResult(journalEntry, true));

        AcquirerAuthorizationResponse response = routingService.authorize(authorizeRequest());

        assertEquals("AUTORISEE", response.status());
        assertEquals(TX_ID, response.transactionId());
        assertEquals("497010******7890", response.maskedPan());
    }

    @Test
    void authorize_firstRequest_callsIssuerOnce() {
        when(binRoutingService.resolveIssuer(any())).thenReturn(ISSUER);
        when(journalService.findOrRecordRequest(any(), eq(ISSUER)))
                .thenReturn(new IdempotentJournalResult(journalEntry, false));
        IssuerAuthorizationResponse issuerResp = new IssuerAuthorizationResponse(
                TX_ID, "AUTORISEE", null, "A1B2C3",
                false, null, 12550L, "497010******7890", null,
                Instant.parse("2026-12-14T10:15:31Z"));
        when(issuerClient.authorize(eq(ISSUER), any())).thenReturn(issuerResp);
        when(journalService.recordResponse(any(), any(), any(), any(), any()))
                .thenReturn(new JournalDecision(TransactionStatus.AUTORISEE, null, "A1B2C3",
                        "497010******7890", 12550L, "MAD",
                        Instant.parse("2026-12-14T10:15:31Z")));

        routingService.authorize(authorizeRequest());

        verify(issuerClient, times(1)).authorize(eq(ISSUER), any());
    }

    @Test
    void authorize_duplicateWhileOtpPending_keepsOtpRequired() {
        Instant expiresAt = Instant.parse("2026-12-14T10:20:31Z");
        journalEntry.applyResponse(TransactionStatus.EN_ATTENTE, null, null,
                Instant.parse("2026-12-14T10:15:31Z"), expiresAt);
        when(binRoutingService.resolveIssuer(any())).thenReturn(ISSUER);
        when(journalService.findOrRecordRequest(any(), eq(ISSUER)))
                .thenReturn(new IdempotentJournalResult(journalEntry, true));

        AcquirerAuthorizationResponse response = routingService.authorize(authorizeRequest());

        assertEquals("EN_ATTENTE", response.status());
        assertTrue(response.otpRequired());
        assertEquals(expiresAt, response.otpExpiresAt());
        verifyNoInteractions(issuerClient);
    }

    /** Deux demandes simultanées : la perdante relit l'entrée de la gagnante et n'appelle pas C. */
    @Test
    void authorize_concurrentDuplicate_rereadsWinnerWithoutCallingIssuer() {
        when(binRoutingService.resolveIssuer(any())).thenReturn(ISSUER);
        when(journalService.findOrRecordRequest(any(), eq(ISSUER)))
                .thenThrow(new DataIntegrityViolationException("uk transaction_id"))
                .thenReturn(new IdempotentJournalResult(journalEntry, true));

        AcquirerAuthorizationResponse response = routingService.authorize(authorizeRequest());

        assertEquals("EN_ATTENTE", response.status());
        assertFalse(response.otpRequired());
        verifyNoInteractions(issuerClient);
    }

    @Test
    void authorize_unknownBinSentTwice_isRefusedTwiceAndJournaledOnce() {
        TransactionJournalEntry refused = TransactionJournalEntry.newRequest(
                TX_ID, 12550L, "MAD", "ECOMMERCE", "497010", "497010******7890",
                "M-0001", "WEB-01", null,
                Instant.parse("2026-12-14T10:15:30Z"), Instant.parse("2026-12-14T10:15:30Z"));
        refused.applyResponse(TransactionStatus.REFUSEE, "BANQUE_INDISPONIBLE", null,
                Instant.parse("2026-12-14T10:15:31Z"));
        when(binRoutingService.resolveIssuer(any())).thenThrow(new UnknownBinException());
        when(journalService.findOrRecordRequest(any(), isNull()))
                .thenReturn(new IdempotentJournalResult(refused, false))
                .thenReturn(new IdempotentJournalResult(refused, true));

        for (int i = 0; i < 2; i++) {
            AcquirerAuthorizationResponse response = routingService.authorize(authorizeRequest());
            assertEquals("REFUSEE", response.status());
            // Contrat : un refus porte toujours un code (CFL-23)
            assertEquals("BANQUE_INDISPONIBLE", response.declineCode());
        }

        verify(journalService, times(1)).recordResponse(
                eq(TX_ID), eq(TransactionStatus.REFUSEE), eq("BANQUE_INDISPONIBLE"), isNull(), any());
        verifyNoInteractions(issuerClient);
    }

    @Test
    void transactionRefusedWithoutIssuer_stateIsReadable_andOperationsConflict() {
        TransactionJournalEntry refused = TransactionJournalEntry.newRequest(
                TX_ID, 12550L, "MAD", "ECOMMERCE", "497010", "497010******7890",
                "M-0001", "WEB-01", null,
                Instant.parse("2026-12-14T10:15:30Z"), Instant.parse("2026-12-14T10:15:30Z"));
        refused.applyResponse(TransactionStatus.REFUSEE, null, null, Instant.parse("2026-12-14T10:15:31Z"));
        when(journalService.findByTransactionId(TX_ID)).thenReturn(Optional.of(refused));

        assertEquals("REFUSEE", routingService.getState(TX_ID).status());
        assertThrows(NoIssuerException.class, () -> routingService.capture(TX_ID, 12550L));
        verifyNoInteractions(issuerClient);
    }

    @Test
    void requestsNeverPrintCardNumberOrCvv() {
        AcquirerAuthorizationRequest request = authorizeRequest();
        assertFalse(request.toString().contains(request.card().pan()));
        assertFalse(request.toString().contains("cvv=" + request.card().cvv()));
        String sent = new IssuerAuthorizationRequest(TX_ID, "4000001234567899", 9, 2028, 100L, "MAD",
                "ECOMMERCE", "M-0001", Instant.now(), "987", "MA").toString();
        assertFalse(sent.contains("4000001234567899"));
        assertFalse(sent.contains("987"));
    }

    // ── CFL-44 : anti-fraude ──────────────────────────────────────────────────

    @Test
    void authorize_suspicious_isRefusedAndNeverReachesTheIssuer() {
        when(binRoutingService.resolveIssuer(any())).thenReturn(ISSUER);
        when(journalService.findOrRecordRequest(any(), eq(ISSUER)))
                .thenReturn(new IdempotentJournalResult(journalEntry, false));
        when(fraudDetection.isSuspicious(any())).thenReturn(true);

        AcquirerAuthorizationResponse response = routingService.authorize(authorizeRequest());

        assertEquals("REFUSEE", response.status());
        assertEquals("SUSPICION_FRAUDE", response.declineCode());
        verify(journalService).recordResponse(
                eq(TX_ID), eq(TransactionStatus.REFUSEE), eq("SUSPICION_FRAUDE"), isNull(), any());
        verifyNoInteractions(issuerClient); // ni autorisation, ni reversal
    }

    /** Un doublon reçoit la réponse conservée : l'anti-fraude ne rejuge pas un paiement déjà traité. */
    @Test
    void authorize_duplicate_isNotCheckedAgain() {
        when(binRoutingService.resolveIssuer(any())).thenReturn(ISSUER);
        when(journalService.findOrRecordRequest(any(), eq(ISSUER)))
                .thenReturn(new IdempotentJournalResult(journalEntry, true));

        routingService.authorize(authorizeRequest());

        verifyNoInteractions(fraudDetection);
    }

    /** La banque n'a jamais reçu ce paiement : l'interroger donnerait une erreur 404. */
    @Test
    void getState_refusedForFraud_isReadFromTheJournal() {
        journalEntry.applyResponse(TransactionStatus.REFUSEE, "SUSPICION_FRAUDE", null,
                Instant.parse("2026-12-14T10:15:31Z"));
        when(journalService.findByTransactionId(TX_ID)).thenReturn(Optional.of(journalEntry));

        AcquirerAuthorizationResponse response = routingService.getState(TX_ID);

        assertEquals("REFUSEE", response.status());
        assertEquals("SUSPICION_FRAUDE", response.declineCode());
        verifyNoInteractions(issuerClient);
    }

    // ── CFL-45 : paiement mobile (QR code) ────────────────────────────────────

    private AcquirerAuthorizationRequest walletRequest() {
        return new AcquirerAuthorizationRequest(
                TX_ID, 12550L, "MAD", "MOBILE_WALLET", null,
                new AcquirerAuthorizationRequest.WalletData("tok_8c1f0e9b2a7d4c3e", "A1B2C3D4E5F6"),
                new AcquirerAuthorizationRequest.MerchantData("M-0001", "Boutique", "TPE-02", "5411", "MA"),
                Instant.parse("2026-12-14T10:15:30Z"));
    }

    @Test
    void wallet_accepted_sendsTheRealCardToTheIssuerWithoutCvv() {
        when(tokenClient.detokenize(any())).thenReturn(
                new TokenClient.Detokenization("ACCEPTE", "4970101234567890", 9, 2028));
        when(binRoutingService.resolveIssuer("4970101234567890")).thenReturn(ISSUER);
        when(journalService.findOrRecordRequest(any(), eq(ISSUER)))
                .thenReturn(new IdempotentJournalResult(journalEntry, false));
        when(issuerClient.authorize(eq(ISSUER), any())).thenReturn(authorized());
        when(journalService.recordResponse(any(), any(), any(), any(), any()))
                .thenReturn(new JournalDecision(TransactionStatus.AUTORISEE, null, "A1B2C3",
                        "497010******7890", 12550L, "MAD", Instant.parse("2026-12-14T10:15:31Z")));

        assertEquals("AUTORISEE", routingService.authorize(walletRequest()).status());

        verify(issuerClient).authorize(eq(ISSUER), argThat(sent -> "4970101234567890".equals(sent.pan())
                && sent.expiryMonth() == 9 && sent.expiryYear() == 2028
                && sent.cvv() == null && "MOBILE_WALLET".equals(sent.channel())));
        verify(fraudDetection).isSuspicious(any()); // les règles de CFL-44 s'appliquent aussi
    }

    @Test
    void wallet_replayedCryptogram_isRefusedWithoutCallingTheIssuer() {
        when(tokenClient.detokenize(any())).thenReturn(new TokenClient.Detokenization("REJEU", null, null, null));
        when(journalService.findOrRecordRequest(any(), isNull()))
                .thenReturn(new IdempotentJournalResult(journalEntry, false));

        AcquirerAuthorizationResponse response = routingService.authorize(walletRequest());

        assertEquals("REFUSEE", response.status());
        assertEquals("SUSPICION_FRAUDE", response.declineCode());
        verify(journalService).recordResponse(
                eq(TX_ID), eq(TransactionStatus.REFUSEE), eq("SUSPICION_FRAUDE"), isNull(), any());
        verifyNoInteractions(issuerClient, binRoutingService);
    }

    /** token-service arrêté : rien n'est journalisé ni envoyé, le même paiement pourra être renvoyé. */
    @Test
    void wallet_tokenServiceDown_leavesNoTrace() {
        when(tokenClient.detokenize(any()))
                .thenThrow(new org.springframework.web.client.ResourceAccessException("injoignable"));

        assertThrows(org.springframework.web.client.ResourceAccessException.class,
                () -> routingService.authorize(walletRequest()));
        verifyNoInteractions(journalService, issuerClient);
    }

    // ── CFL-41 : timeout émetteur + reversal automatique ─────────────────────

    /** Timeout émetteur : reversal envoyé avec motif TIMEOUT, réponse ANNULEE à A. */
    @Test
    void authorize_timeout_sendsReversalAndReturnsAnnulee() throws Exception {
        // TimeLimiter avec timeout court (100 ms), inférieur aux 200 ms de la banque simulée.
        TimeLimiterRegistry shortRegistry = TimeLimiterRegistry.of(
                TimeLimiterConfig.custom().timeoutDuration(Duration.ofMillis(100)).build());
        AuthorizationRoutingService svc = new AuthorizationRoutingService(
                binRoutingService, issuerClient, tokenClient, journalService, shortRegistry,
                closedCircuit(), new FaultModeHolder(), fraudDetection, nopMetrics());

        when(binRoutingService.resolveIssuer(any())).thenReturn(ISSUER);
        when(journalService.findOrRecordRequest(any(), eq(ISSUER)))
                .thenReturn(new IdempotentJournalResult(journalEntry, false));
        // L'appel à l'émetteur bloque suffisamment longtemps pour déclencher le timeout.
        when(issuerClient.authorize(eq(ISSUER), any())).thenAnswer(inv -> {
            Thread.sleep(200);
            return null;
        });
        IssuerOperationResponse reversalResp = new IssuerOperationResponse(
                TX_ID, null, "SUCCESS", null, "ANNULEE",
                null, null, null, Instant.parse("2026-12-14T10:15:36Z"));
        when(issuerClient.reverse(eq(ISSUER), eq(TX_ID), eq("TIMEOUT"))).thenReturn(reversalResp);
        when(journalService.recordResponse(eq(TX_ID), eq(TransactionStatus.ANNULEE), eq("BANQUE_INDISPONIBLE"), isNull(), any()))
                .thenReturn(new JournalDecision(TransactionStatus.ANNULEE, null, null,
                        "497010******7890", 12550L, "MAD", reversalResp.respondedAt()));

        AcquirerAuthorizationResponse response = svc.authorize(authorizeRequest());

        assertEquals("ANNULEE", response.status());
        assertEquals("BANQUE_INDISPONIBLE", response.declineCode());
        assertEquals(TX_ID, response.transactionId());
        verify(issuerClient).reverse(ISSUER, TX_ID, "TIMEOUT");
        verify(journalService).recordResponse(
                eq(TX_ID), eq(TransactionStatus.ANNULEE), eq("BANQUE_INDISPONIBLE"), isNull(), any());
    }

    /** Timeout + reversal lui-même échoue : ANNULEE journalisée quand même, exception remontée. */
    @Test
    void authorize_timeout_reversalFails_journalsAnnuleeAndRethrows() {
        TimeLimiterRegistry shortRegistry = TimeLimiterRegistry.of(
                TimeLimiterConfig.custom().timeoutDuration(Duration.ofMillis(100)).build());
        AuthorizationRoutingService svc = new AuthorizationRoutingService(
                binRoutingService, issuerClient, tokenClient, journalService, shortRegistry,
                closedCircuit(), new FaultModeHolder(), fraudDetection, nopMetrics());

        when(binRoutingService.resolveIssuer(any())).thenReturn(ISSUER);
        when(journalService.findOrRecordRequest(any(), eq(ISSUER)))
                .thenReturn(new IdempotentJournalResult(journalEntry, false));
        when(issuerClient.authorize(eq(ISSUER), any())).thenAnswer(inv -> {
            Thread.sleep(200);
            return null;
        });
        when(issuerClient.reverse(eq(ISSUER), eq(TX_ID), eq("TIMEOUT")))
                .thenThrow(new org.springframework.web.client.ResourceAccessException("réseau indisponible"));
        when(journalService.recordResponse(eq(TX_ID), eq(TransactionStatus.ANNULEE), eq("BANQUE_INDISPONIBLE"), isNull(), any()))
                .thenReturn(new JournalDecision(TransactionStatus.ANNULEE, null, null,
                        "497010******7890", 12550L, "MAD", Instant.now()));

        assertThrows(org.springframework.web.client.ResourceAccessException.class,
                () -> svc.authorize(authorizeRequest()));
        verify(issuerClient, times(3)).reverse(ISSUER, TX_ID, "TIMEOUT");
        verify(journalService).setReversalPending(TX_ID, true); // PendingReversalJob prend la suite
        verify(journalService).recordResponse(
                eq(TX_ID), eq(TransactionStatus.ANNULEE), eq("BANQUE_INDISPONIBLE"), isNull(), any());
    }

    /** CFL-74 : une coupure brève pendant l'annulation ne laisse rien à reprendre. */
    @Test
    void lostAnswer_reversalPassesOnSecondTry() {
        AuthorizationRoutingService svc = serviceWithFault(FaultMode.REPONSE_PERDUE, Duration.ofSeconds(10));
        when(issuerClient.authorize(eq(ISSUER), any())).thenReturn(authorized());
        when(issuerClient.reverse(ISSUER, TX_ID, "TIMEOUT"))
                .thenThrow(new org.springframework.web.client.ResourceAccessException("coupure"))
                .thenReturn(new IssuerOperationResponse(TX_ID, null, "SUCCESS", null, "ANNULEE",
                        null, null, null, Instant.parse("2026-12-14T10:15:36Z")));

        assertEquals("ANNULEE", svc.authorize(authorizeRequest()).status());

        verify(issuerClient, times(2)).reverse(ISSUER, TX_ID, "TIMEOUT");
        verify(journalService, never()).setReversalPending(any(), anyBoolean());
    }

    /** Double annulation : transaction déjà ANNULEE — pas de nouvel appel à l'émetteur. */
    @Test
    void cancel_alreadyAnnulee_shortCircuitsWithoutCallingIssuer() {
        journalEntry.applyResponse(TransactionStatus.ANNULEE, null, null,
                Instant.parse("2026-12-14T10:15:35Z"));
        when(journalService.findByTransactionId(TX_ID)).thenReturn(Optional.of(journalEntry));

        AcquirerAuthorizationResponse response = routingService.cancel(TX_ID, "CANCELLATION");

        assertEquals("ANNULEE", response.status());
        assertEquals(TX_ID, response.transactionId());
        verifyNoInteractions(issuerClient);
        verify(journalService, never()).recordResponse(any(), any(), any(), any(), any());
    }

    // ── CFL-43 : mode panne ───────────────────────────────────────────────────

    private AuthorizationRoutingService serviceWithFault(FaultMode mode, Duration timeout) {
        FaultModeHolder holder = new FaultModeHolder();
        holder.set(mode);
        when(binRoutingService.resolveIssuer(any())).thenReturn(ISSUER);
        when(journalService.findOrRecordRequest(any(), eq(ISSUER)))
                .thenReturn(new IdempotentJournalResult(journalEntry, false));
        return new AuthorizationRoutingService(binRoutingService, issuerClient, tokenClient, journalService,
                TimeLimiterRegistry.of(TimeLimiterConfig.custom().timeoutDuration(timeout).build()),
                closedCircuit(), holder, fraudDetection, nopMetrics());
    }

    private static IssuerAuthorizationResponse authorized() {
        return new IssuerAuthorizationResponse(TX_ID, "AUTORISEE", null, "A1B2C3", false, null, 12550L,
                "497010******7890", null, Instant.parse("2026-12-14T10:15:31Z"));
    }

    private void reversalAccepted() {
        when(issuerClient.reverse(ISSUER, TX_ID, "TIMEOUT")).thenReturn(new IssuerOperationResponse(
                TX_ID, null, "SUCCESS", null, "ANNULEE", null, null, null, Instant.parse("2026-12-14T10:15:36Z")));
    }

    /** La banque a bien traité la vraie demande, mais répond trop tard : l'argent est libéré. */
    @Test
    void slowBank_reachesTheTimeLimiter_andIsReversed() {
        AuthorizationRoutingService svc = serviceWithFault(FaultMode.BANQUE_LENTE, Duration.ofSeconds(1));
        when(issuerClient.authorize(eq(ISSUER), any())).thenReturn(authorized());
        reversalAccepted();

        AcquirerAuthorizationResponse response = svc.authorize(authorizeRequest());

        assertEquals("ANNULEE", response.status());
        assertEquals("BANQUE_INDISPONIBLE", response.declineCode());
        verify(issuerClient).authorize(eq(ISSUER), any());
        verify(issuerClient).reverse(ISSUER, TX_ID, "TIMEOUT");
    }

    /** Même vraie demande (carte complète) que sans panne : sinon la banque la rejette et rien n'est à annuler. */
    @Test
    void lostAnswer_sendsTheRealRequest_thenReverses() {
        AuthorizationRoutingService svc = serviceWithFault(FaultMode.REPONSE_PERDUE, Duration.ofSeconds(10));
        when(issuerClient.authorize(eq(ISSUER), any())).thenReturn(authorized());
        reversalAccepted();
        AcquirerAuthorizationRequest request = authorizeRequest();

        AcquirerAuthorizationResponse response = svc.authorize(request);

        assertEquals("ANNULEE", response.status());
        verify(issuerClient).authorize(eq(ISSUER), argThat(sent -> request.card().pan().equals(sent.pan())));
        verify(issuerClient).reverse(ISSUER, TX_ID, "TIMEOUT");
    }

    @Test
    void unreachableBank_neverCallsTheIssuer() {
        AuthorizationRoutingService svc = serviceWithFault(FaultMode.BANQUE_INDISPONIBLE, Duration.ofSeconds(10));

        assertThrows(org.springframework.web.client.ResourceAccessException.class,
                () -> svc.authorize(authorizeRequest()));
        verifyNoInteractions(issuerClient);
    }

    @Test
    void duplicatedMessage_reachesTheIssuerTwice_andIsNotReversed() {
        AuthorizationRoutingService svc = serviceWithFault(FaultMode.MESSAGE_DUPLIQUE, Duration.ofSeconds(10));
        when(issuerClient.authorize(eq(ISSUER), any())).thenReturn(authorized());
        when(journalService.recordResponse(any(), any(), any(), any(), any()))
                .thenReturn(new JournalDecision(TransactionStatus.AUTORISEE, null, "A1B2C3",
                        "497010******7890", 12550L, "MAD", Instant.parse("2026-12-14T10:15:31Z")));

        assertEquals("AUTORISEE", svc.authorize(authorizeRequest()).status());
        verify(issuerClient, times(2)).authorize(eq(ISSUER), any());
        verify(issuerClient, never()).reverse(any(), any(), any());
    }

    /** CFL-41 : l'appel part sur un autre thread, l'identifiant de suivi doit y être aussi. */
    @Test
    void issuerCall_keepsTheCorrelationId() {
        AuthorizationRoutingService svc = serviceWithFault(null, Duration.ofSeconds(10));
        java.util.concurrent.atomic.AtomicReference<String> seen = new java.util.concurrent.atomic.AtomicReference<>();
        when(issuerClient.authorize(eq(ISSUER), any())).thenAnswer(call -> {
            seen.set(org.slf4j.MDC.get("correlationId"));
            return authorized();
        });
        when(journalService.recordResponse(any(), any(), any(), any(), any()))
                .thenReturn(new JournalDecision(TransactionStatus.AUTORISEE, null, "A1B2C3",
                        "497010******7890", 12550L, "MAD", Instant.parse("2026-12-14T10:15:31Z")));
        org.slf4j.MDC.put("correlationId", "suivi-123");
        try {
            svc.authorize(authorizeRequest());
        } finally {
            org.slf4j.MDC.remove("correlationId");
        }
        assertEquals("suivi-123", seen.get());
    }
}
