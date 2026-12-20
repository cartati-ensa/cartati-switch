package com.cartati.switching.routing;

import com.cartati.switching.journal.JournalDecision;
import com.cartati.switching.journal.TransactionJournalEntry;
import com.cartati.switching.journal.TransactionJournalService;
import com.cartati.switching.journal.TransactionStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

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
    @Mock private TransactionJournalService journalService;

    @InjectMocks
    private AuthorizationRoutingService routingService;

    private TransactionJournalEntry journalEntry;

    @BeforeEach
    void setUp() {
        journalEntry = TransactionJournalEntry.newRequest(
                TX_ID, 12550L, "MAD", "ECOMMERCE",
                "497010", "497010******7890",
                "M-0001", "WEB-01", ISSUER,
                Instant.parse("2026-12-14T10:15:30Z"),
                Instant.parse("2026-12-14T10:15:30Z")
        );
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
        when(journalService.recordResponse(eq(TX_ID), eq(TransactionStatus.CAPTUREE), isNull(), isNull(), any()))
                .thenReturn(new JournalDecision(TransactionStatus.CAPTUREE, null, null,
                        "497010******7890", 12550L, "MAD", issuerResp.respondedAt()));

        AcquirerAuthorizationResponse response = routingService.capture(TX_ID, 12550L);

        assertEquals("CAPTUREE", response.status());
        assertEquals(12550L, response.capturedAmount());
        verify(issuerClient).capture(ISSUER, TX_ID, 12550L);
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
        IssuerOperationResponse issuerResp = new IssuerOperationResponse(
                TX_ID, REFUND_ID, "SUCCESS", null, "REMBOURSEE",
                null, 5000L, "Remboursement OK", Instant.parse("2026-12-14T10:15:37Z"));
        when(issuerClient.refund(eq(ISSUER), eq(TX_ID), eq(REFUND_ID), eq(5000L))).thenReturn(issuerResp);
        when(journalService.recordResponse(eq(TX_ID), eq(TransactionStatus.REMBOURSEE), isNull(), isNull(), any()))
                .thenReturn(new JournalDecision(TransactionStatus.REMBOURSEE, null, null,
                        "497010******7890", 12550L, "MAD", issuerResp.respondedAt()));

        RefundResponse response = routingService.refund(TX_ID, REFUND_ID, 5000L);

        assertEquals("ACCEPTE", response.refundStatus());
        assertEquals(REFUND_ID, response.refundId());
        assertEquals(5000L, response.refundedAmount());
        assertEquals("REMBOURSEE", response.transactionStatus());
        verify(issuerClient).refund(ISSUER, TX_ID, REFUND_ID, 5000L);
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
    }

    @Test
    void refund_unknownTransaction_throwsUnknownTransactionException() {
        when(journalService.findByTransactionId(TX_ID)).thenReturn(Optional.empty());

        assertThrows(UnknownTransactionException.class,
                () -> routingService.refund(TX_ID, REFUND_ID, 5000L));
        verifyNoInteractions(issuerClient);
    }
}
