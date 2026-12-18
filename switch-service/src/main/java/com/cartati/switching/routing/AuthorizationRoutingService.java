package com.cartati.switching.routing;

import com.cartati.switching.common.PanMasker;
import com.cartati.switching.journal.JournalDecision;
import com.cartati.switching.journal.TransactionJournalEntry;
import com.cartati.switching.journal.TransactionJournalService;
import com.cartati.switching.journal.TransactionStatus;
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
            Instant now = Instant.now();

            // CFL-39 : journaliser la demande puis le refus
            journalService.recordRequest(request, null);
            journalService.recordResponse(request.transactionId(),
                    TransactionStatus.REFUSEE, "SUSPICION_FRAUDE", null, now);

            return new AcquirerAuthorizationResponse(
                    request.transactionId(),
                    "REFUSEE",
                    "SUSPICION_FRAUDE",
                    "Canal MOBILE_WALLET non encore supporté par le routage BIN",
                    null,
                    false,
                    null,
                    null,
                    request.amount(),
                    null,
                    null,
                    request.currency(),
                    now
            );
        }

        String pan = request.card().pan();

        String issuerService;

        try {
            issuerService = binRoutingService.resolveIssuer(pan);
        } catch (UnknownBinException exception) {
            Instant now = Instant.now();

            // CFL-39 : journaliser la demande puis le refus (aucun émetteur pour ce BIN)
            journalService.recordRequest(request, null);
            journalService.recordResponse(request.transactionId(),
                    TransactionStatus.REFUSEE, null, null, now);

            return new AcquirerAuthorizationResponse(
                    request.transactionId(),
                    "REFUSEE",
                    null,
                    "Aucun émetteur configuré pour ce BIN",
                    null,
                    false,
                    null,
                    PanMasker.mask(pan),
                    request.amount(),
                    null,
                    null,
                    request.currency(),
                    now
            );
        }

        // CFL-39 : journaliser la demande AVANT l'appel à l'émetteur (statut EN_ATTENTE).
        // Si l'émetteur ne répond pas, la ligne reste EN_ATTENTE (géré par CFL-41).
        journalService.recordRequest(request, issuerService);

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
     * CFL-48 : relais de l'OTP vers l'émetteur. On retrouve l'émetteur depuis l'entrée de journal
     * existante (pas de nouvelle autorisation/transactionId/réservation). La décision réelle de C est
     * journalisée ; un état terminal déjà enregistré n'est jamais rétrogradé par une réponse EN_ATTENTE tardive.
     */
    public AcquirerAuthorizationResponse submitOtp(UUID transactionId, String otp) {
        TransactionJournalEntry entry = journalService.findByTransactionId(transactionId)
                .orElseThrow(() -> new UnknownTransactionException(transactionId));

        // Appel réseau HORS transaction/verrou.
        IssuerAuthorizationResponse issuerResponse =
                issuerClient.submitOtp(entry.getIssuerService(), transactionId, otp);
        return relay(transactionId, issuerResponse);
    }

    /**
     * CFL-48 : lecture d'état A→B→C. Interroge l'émetteur (GET) pour refléter notamment l'expiration
     * d'un OTP jamais soumis, puis met à jour le journal (sans rétrograder un état terminal).
     */
    public AcquirerAuthorizationResponse getState(UUID transactionId) {
        TransactionJournalEntry entry = journalService.findByTransactionId(transactionId)
                .orElseThrow(() -> new UnknownTransactionException(transactionId));

        // Appel réseau HORS transaction/verrou.
        IssuerAuthorizationResponse issuerResponse =
                issuerClient.getState(entry.getIssuerService(), transactionId);
        return relay(transactionId, issuerResponse);
    }

    /**
     * CFL-48 : enregistre la réponse de l'émetteur au point de persistance (garde-fou anti-rétrogradation)
     * puis bâtit la réponse A à partir de la décision réellement conservée. {@code otpRequired}/{@code otpExpiresAt}
     * ne sont exposés que si l'état conservé est EN_ATTENTE.
     */
    private AcquirerAuthorizationResponse relay(UUID transactionId, IssuerAuthorizationResponse issuerResponse) {
        Instant respondedAt = issuerResponse.respondedAt() != null ? issuerResponse.respondedAt() : Instant.now();
        TransactionStatus newStatus = TransactionStatus.fromValue(issuerResponse.status());

        JournalDecision decision = journalService.recordResponse(
                transactionId, newStatus, issuerResponse.declineCode(), issuerResponse.authorizationCode(), respondedAt);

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
}