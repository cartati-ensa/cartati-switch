package com.cartati.switching.routing;

import com.cartati.switching.common.PanMasker;
import com.cartati.switching.journal.JournalDecision;
import com.cartati.switching.journal.TransactionJournalEntry;
import com.cartati.switching.journal.TransactionJournalService;
import com.cartati.switching.journal.TransactionJournalService.IdempotentJournalResult;
import com.cartati.switching.journal.TransactionStatus;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.UUID;

@Service
public class AuthorizationRoutingService {

    private final BinRoutingService binRoutingService;
    private final IssuerClient issuerClient;
    private final TransactionJournalService journalService;

    public AuthorizationRoutingService(
            BinRoutingService binRoutingService,
            IssuerClient issuerClient,
            TransactionJournalService journalService
    ) {
        this.binRoutingService = binRoutingService;
        this.issuerClient = issuerClient;
        this.journalService = journalService;
    }


    public AcquirerAuthorizationResponse authorize(
            AcquirerAuthorizationRequest request
    ) {
        if ("MOBILE_WALLET".equals(request.channel()) || request.card() == null) {
            return refuseWithoutIssuer(request, "SUSPICION_FRAUDE",
                    "Canal MOBILE_WALLET non encore supporté par le routage BIN");
        }

        String pan = request.card().pan();

        String issuerService;

        try {
            issuerService = binRoutingService.resolveIssuer(pan);
        } catch (UnknownBinException exception) {
            return refuseWithoutIssuer(request, "BANQUE_INDISPONIBLE", "Aucun émetteur configuré pour ce BIN");
        }

        // CFL-40 : idempotence — si le transactionId est déjà dans le journal, renvoyer
        // la réponse conservée sans aucun nouvel appel à C.
        IdempotentJournalResult journalResult = journalOnce(request, issuerService);
        if (journalResult.alreadyExists()) {
            return buildResponseFromEntry(journalResult.entry());
        }

        IssuerAuthorizationRequest issuerRequest =
                new IssuerAuthorizationRequest(
                        request.transactionId(),
                        pan,
                        request.card().expiryMonth(),
                        request.card().expiryYear(),
                        request.amount(),
                        request.currency(),
                        request.channel(),
                        request.merchant().merchantId(),
                        request.requestedAt(),
                        request.card().cvv(),
                        request.merchant().country()
                );

        // Appel réseau HORS transaction, puis enregistrement garde-fou + réponse cohérente (relay commun).
        IssuerAuthorizationResponse issuerResponse =
                issuerClient.authorize(issuerService, issuerRequest);
        return relay(request.transactionId(), issuerResponse);
    }

    /**
     * CFL-40 : journalise la demande une seule fois. Si deux demandes identiques arrivent en même temps,
     * la contrainte d'unicité en rejette une : on relit alors l'entrée de la gagnante (déjà validée en
     * base), donc un seul appel part vers C.
     */
    private IdempotentJournalResult journalOnce(AcquirerAuthorizationRequest request, String issuerService) {
        try {
            return journalService.findOrRecordRequest(request, issuerService);
        } catch (DataIntegrityViolationException concurrentInsert) {
            return journalService.findOrRecordRequest(request, issuerService);
        }
    }

    /** CFL-39/CFL-40 : refus décidé par B sans appeler d'émetteur, journalisé une seule fois. */
    private AcquirerAuthorizationResponse refuseWithoutIssuer(
            AcquirerAuthorizationRequest request, String declineCode, String message) {
        IdempotentJournalResult journalResult = journalOnce(request, null);
        if (journalResult.alreadyExists()) {
            return buildResponseFromEntry(journalResult.entry());
        }
        Instant now = Instant.now();
        journalService.recordResponse(request.transactionId(),
                TransactionStatus.REFUSEE, declineCode, null, now);
        return new AcquirerAuthorizationResponse(
                request.transactionId(),
                TransactionStatus.REFUSEE.name(),
                declineCode,
                message,
                null,
                false,
                null,
                request.card() != null ? PanMasker.mask(request.card().pan()) : null,
                request.amount(),
                null,
                null,
                request.currency(),
                now
        );
    }

    /**
     * CFL-48 : relais de l'OTP vers l'émetteur. On retrouve l'émetteur depuis l'entrée de journal
     * existante (pas de nouvelle autorisation/transactionId/réservation). La décision réelle de C est
     * journalisée ; un état terminal déjà enregistré n'est jamais rétrogradé par une réponse EN_ATTENTE tardive.
     */
    public AcquirerAuthorizationResponse submitOtp(UUID transactionId, String otp) {
        TransactionJournalEntry entry = journalService.findByTransactionId(transactionId)
                .orElseThrow(() -> new UnknownTransactionException(transactionId));

        // Appel réseau HORS transaction/verrou.
        IssuerAuthorizationResponse issuerResponse =
                issuerClient.submitOtp(issuerOf(entry), transactionId, otp);
        return relay(transactionId, issuerResponse);
    }

    /**
     * CFL-48 : lecture d'état A→B→C. Interroge l'émetteur (GET) pour refléter notamment l'expiration
     * d'un OTP jamais soumis, puis met à jour le journal (sans rétrograder un état terminal).
     */
    public AcquirerAuthorizationResponse getState(UUID transactionId) {
        TransactionJournalEntry entry = journalService.findByTransactionId(transactionId)
                .orElseThrow(() -> new UnknownTransactionException(transactionId));

        if (entry.getIssuerService() == null) {
            return buildResponseFromEntry(entry); // refusée par le switch : aucun émetteur à interroger
        }
        // Appel réseau HORS transaction/verrou.
        IssuerAuthorizationResponse issuerResponse =
                issuerClient.getState(entry.getIssuerService(), transactionId);
        return relay(transactionId, issuerResponse);
    }

    /**
     * CFL-40 : reconstruit une réponse A à partir d'une entrée de journal existante (doublon détecté).
     * Aucun appel réseau vers C.
     */
    private AcquirerAuthorizationResponse buildResponseFromEntry(TransactionJournalEntry entry) {
        // Paiement en attente d'OTP : le doublon doit rester utilisable (même otpRequired / otpExpiresAt).
        boolean otpPending = entry.getStatus() == TransactionStatus.EN_ATTENTE && entry.getOtpExpiresAt() != null;
        return new AcquirerAuthorizationResponse(
                entry.getTransactionId(),
                entry.getStatus().name(),
                entry.getDeclineCode(),
                null,
                entry.getAuthorizationCode(),
                otpPending,
                otpPending ? entry.getOtpExpiresAt() : null,
                entry.getMaskedPan(),
                entry.getAmount(),
                null,
                null,
                entry.getCurrency(),
                entry.getRespondedAt() != null ? entry.getRespondedAt() : entry.getReceivedAt()
        );
    }

    /**
     * CFL-48 : enregistre la réponse de l'émetteur au point de persistance (garde-fou anti-rétrogradation)
     * puis bâtit la réponse A à partir de la décision réellement conservée. {@code otpRequired}/{@code otpExpiresAt}
     * ne sont exposés que si l'état conservé est EN_ATTENTE.
     */
    private AcquirerAuthorizationResponse relay(UUID transactionId, IssuerAuthorizationResponse issuerResponse) {
        Instant respondedAt = issuerResponse.respondedAt() != null ? issuerResponse.respondedAt() : Instant.now();
        TransactionStatus newStatus = TransactionStatus.fromValue(issuerResponse.status());

        JournalDecision decision = issuerResponse.otpRequired()
                ? journalService.recordResponse(transactionId, newStatus, issuerResponse.declineCode(),
                        issuerResponse.authorizationCode(), respondedAt, issuerResponse.otpExpiresAt())
                : journalService.recordResponse(transactionId, newStatus, issuerResponse.declineCode(),
                        issuerResponse.authorizationCode(), respondedAt);

        boolean pending = decision.status() == TransactionStatus.EN_ATTENTE;
        // Si la réponse de l'émetteur a été ignorée (ex. EN_ATTENTE tardive sur décision finale conservée),
        // ne pas reporter son message sur la décision finale.
        boolean applied = decision.status() == newStatus;
        String message = applied ? issuerResponse.message() : null;
        return new AcquirerAuthorizationResponse(
                transactionId,
                decision.status().name(),
                decision.declineCode(),
                message,
                decision.authorizationCode(),
                pending && issuerResponse.otpRequired(),
                pending ? issuerResponse.otpExpiresAt() : null,
                issuerResponse.maskedPan() != null ? issuerResponse.maskedPan() : decision.maskedPan(),
                decision.amount(),
                null,
                null,
                decision.currency(),
                decision.respondedAt() != null ? decision.respondedAt() : respondedAt
        );
    }

    /**
     * CFL-69 : annulation A→B→C.
     * Traduit le motif A→B en raison B→C, envoie le reversal à l'émetteur,
     * met à jour le journal et renvoie la réponse à A.
     */
    public AcquirerAuthorizationResponse cancel(UUID transactionId, String reason) {
        TransactionJournalEntry entry = journalService.findByTransactionId(transactionId)
                .orElseThrow(() -> new UnknownTransactionException(transactionId));

        String issuerReason = "ACQUIRER_TIMEOUT".equals(reason) ? "TIMEOUT" : "CANCELLATION";

        IssuerOperationResponse issuerResponse =
                issuerClient.reverse(issuerOf(entry), transactionId, issuerReason);

        Instant respondedAt = issuerResponse.respondedAt() != null ? issuerResponse.respondedAt() : Instant.now();
        TransactionStatus newStatus = TransactionStatus.fromValue(issuerResponse.transactionStatus());
        journalService.recordResponse(transactionId, newStatus, issuerResponse.declineCode(), null, respondedAt);

        return new AcquirerAuthorizationResponse(
                transactionId,
                newStatus.name(),
                issuerResponse.declineCode(),
                issuerResponse.message(),
                null, false, null,
                entry.getMaskedPan(),
                entry.getAmount(), null, null,
                entry.getCurrency(),
                respondedAt
        );
    }

    /**
     * CFL-69 : capture A→B→C.
     * Transmet la capture à l'émetteur, met à jour le journal (AUTORISEE → CAPTUREE)
     * et renvoie la réponse à A.
     */
    public AcquirerAuthorizationResponse capture(UUID transactionId, long amountCents) {
        TransactionJournalEntry entry = journalService.findByTransactionId(transactionId)
                .orElseThrow(() -> new UnknownTransactionException(transactionId));

        IssuerOperationResponse issuerResponse =
                issuerClient.capture(issuerOf(entry), transactionId, amountCents);

        Instant respondedAt = issuerResponse.respondedAt() != null ? issuerResponse.respondedAt() : Instant.now();
        TransactionStatus newStatus = TransactionStatus.fromValue(issuerResponse.transactionStatus());
        // CFL-61 : seule une capture acceptée est un mouvement d'argent à compenser.
        if (isSuccess(issuerResponse)) {
            long captured = issuerResponse.capturedAmountCents() != null
                    ? issuerResponse.capturedAmountCents() : amountCents;
            journalService.recordCapture(transactionId, newStatus, captured, respondedAt);
        } else {
            journalService.recordResponse(transactionId, newStatus, null, null, respondedAt);
        }

        return new AcquirerAuthorizationResponse(
                transactionId,
                newStatus.name(),
                null, issuerResponse.message(), null,
                false, null,
                entry.getMaskedPan(),
                entry.getAmount(),
                issuerResponse.capturedAmountCents(),
                null,
                entry.getCurrency(),
                respondedAt
        );
    }

    /**
     * CFL-69 : remboursement A→B→C.
     * Transmet le remboursement à l'émetteur avec l'operationId = refundId de A (idempotence),
     * met à jour le journal et renvoie la réponse à A au format RefundResponse.
     */
    public RefundResponse refund(UUID transactionId, UUID refundId, long amountCents) {
        TransactionJournalEntry entry = journalService.findByTransactionId(transactionId)
                .orElseThrow(() -> new UnknownTransactionException(transactionId));

        IssuerOperationResponse issuerResponse =
                issuerClient.refund(issuerOf(entry), transactionId, refundId, amountCents);

        Instant respondedAt = issuerResponse.respondedAt() != null ? issuerResponse.respondedAt() : Instant.now();
        TransactionStatus newStatus = TransactionStatus.fromValue(issuerResponse.transactionStatus());
        boolean success = isSuccess(issuerResponse);
        // CFL-61 : montant de CE remboursement (refundedAmountCents est le cumul de tous les remboursements).
        if (success) {
            journalService.recordRefund(transactionId, refundId, newStatus, amountCents, respondedAt);
        } else {
            journalService.recordResponse(transactionId, newStatus, null, null, respondedAt);
        }

        return new RefundResponse(
                transactionId,
                refundId,
                success ? "ACCEPTE" : "REFUSE",
                issuerResponse.declineCode(),
                amountCents,
                newStatus.name(),
                issuerResponse.refundedAmountCents() != null ? issuerResponse.refundedAmountCents() : 0L,
                respondedAt
        );
    }

    private static boolean isSuccess(IssuerOperationResponse issuerResponse) {
        return "SUCCESS".equals(issuerResponse.result());
    }

    private static String issuerOf(TransactionJournalEntry entry) {
        if (entry.getIssuerService() == null) {
            throw new NoIssuerException(entry.getTransactionId());
        }
        return entry.getIssuerService();
    }
}
