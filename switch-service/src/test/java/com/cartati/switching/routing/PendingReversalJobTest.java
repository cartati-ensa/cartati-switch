package com.cartati.switching.routing;

import com.cartati.switching.journal.TransactionJournalEntry;
import com.cartati.switching.journal.TransactionJournalService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** CFL-74 : une annulation perdue est relancée jusqu'à la réponse de la banque. */
class PendingReversalJobTest {

    private final TransactionJournalService journalService = mock(TransactionJournalService.class);
    private final IssuerClient issuerClient = mock(IssuerClient.class);
    private final PendingReversalJob job = new PendingReversalJob(journalService, issuerClient);

    private static TransactionJournalEntry pending(String issuer) {
        Instant now = Instant.parse("2026-12-14T10:15:30Z");
        return TransactionJournalEntry.newRequest(UUID.randomUUID(), 12550L, "MAD", "ECOMMERCE", "400000",
                "400000******7890", "M-0001", "WEB-01", issuer, now, now);
    }

    private static IssuerOperationResponse confirmed(UUID transactionId) {
        return new IssuerOperationResponse(
                transactionId, null, "SUCCESS", null, "ANNULEE", null, null, null, Instant.now());
    }

    @Test
    void confirmedReversalIsNoLongerPending() {
        TransactionJournalEntry entry = pending("issuer-service");
        when(journalService.pendingReversals()).thenReturn(List.of(entry));
        when(issuerClient.reverse("issuer-service", entry.getTransactionId(), "TIMEOUT"))
                .thenReturn(confirmed(entry.getTransactionId()));

        job.resend();

        verify(journalService).setReversalPending(entry.getTransactionId(), false);
    }

    @Test
    void unreachableBankIsTriedOnceAndDoesNotDelayTheOthers() {
        TransactionJournalEntry first = pending("bank-a");
        TransactionJournalEntry second = pending("bank-a");
        TransactionJournalEntry other = pending("bank-b");
        when(journalService.pendingReversals()).thenReturn(List.of(first, second, other));
        when(issuerClient.reverse(eq("bank-a"), any(), any())).thenThrow(new ResourceAccessException("injoignable"));
        when(issuerClient.reverse("bank-b", other.getTransactionId(), "TIMEOUT"))
                .thenReturn(confirmed(other.getTransactionId()));

        job.resend();

        verify(issuerClient).reverse("bank-a", first.getTransactionId(), "TIMEOUT");
        verify(issuerClient, never()).reverse("bank-a", second.getTransactionId(), "TIMEOUT");
        verify(journalService, never()).setReversalPending(eq(first.getTransactionId()), anyBoolean());
        verify(journalService).setReversalPending(other.getTransactionId(), false);
    }

    @Test
    void refusedReversalIsNotRepeatedForever() {
        TransactionJournalEntry entry = pending("issuer-service");
        when(journalService.pendingReversals()).thenReturn(List.of(entry));
        when(issuerClient.reverse(any(), any(), any()))
                .thenThrow(new HttpClientErrorException(HttpStatus.CONFLICT));

        job.resend();

        verify(journalService).setReversalPending(entry.getTransactionId(), false);
    }
}
