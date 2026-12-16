package com.cartati.switching.routing;

import com.cartati.switching.common.PanMasker;
import com.cartati.switching.journal.TransactionJournalService;
import com.cartati.switching.journal.TransactionStatus;
import org.springframework.stereotype.Service;

import java.time.Instant;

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

        IssuerAuthorizationResponse issuerResponse =
                issuerClient.authorize(issuerService, issuerRequest);

        Instant respondedAt = issuerResponse.respondedAt() != null
                ? issuerResponse.respondedAt()
                : Instant.now();

        // CFL-39 : journaliser la réponse de l'émetteur
        journalService.recordResponse(request.transactionId(),
                TransactionStatus.fromValue(issuerResponse.status()),
                issuerResponse.declineCode(),
                issuerResponse.authorizationCode(),
                respondedAt);

        return new AcquirerAuthorizationResponse(
                issuerResponse.transactionId(),
                issuerResponse.status(),
                issuerResponse.declineCode(),
                issuerResponse.message(),
                issuerResponse.authorizationCode(),
                issuerResponse.otpRequired(),
                issuerResponse.otpExpiresAt(),
                issuerResponse.maskedPan(),
                request.amount(),
                null,
                null,
                request.currency(),
                respondedAt
        );
    }
}