package com.cartati.switching.routing;

import com.cartati.switching.admin.FaultMode;
import com.cartati.switching.admin.FaultModeHolder;
import com.cartati.switching.common.PanMasker;
import com.cartati.switching.fraud.FraudDetectionService;
import com.cartati.switching.journal.JournalDecision;
import com.cartati.switching.journal.TransactionJournalEntry;
import com.cartati.switching.journal.TransactionJournalService;
import com.cartati.switching.journal.TransactionJournalService.IdempotentJournalResult;
import com.cartati.switching.journal.TransactionStatus;
import com.cartati.switching.metrics.PaymentMetrics;
import com.cartati.switching.resilience.IssuerCircuitBreaker;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.timelimiter.TimeLimiter;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import io.micrometer.context.ContextSnapshotFactory;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;

@Service
public class AuthorizationRoutingService {

    private static final Logger log = LoggerFactory.getLogger(AuthorizationRoutingService.class);

    /** Nom de l'instance TimeLimiter déclarée dans application.yml (CFL-41). */
    private static final String TIMELIMITER_INSTANCE = "issuer-authorize";

    /** Contrat A→B : raison donnée à A quand la banque n'a pas répondu à temps. */
    private static final String NO_ANSWER_CODE = "BANQUE_INDISPONIBLE";

    /** CFL-44 : refus de l'anti-fraude du switch (la banque utilise aussi ce code, pour un CVV faux). */
    private static final String FRAUD_CODE = "SUSPICION_FRAUDE";
    private static final String FRAUD_MESSAGE = "Paiement refusé par mesure de sécurité";

    /** CFL-43 : retard simulé, plus long que le TimeLimiter (5 s). */
    private static final long SLOW_BANK_DELAY_MS = 8_000;

    private final BinRoutingService binRoutingService;
    private final IssuerClient issuerClient;
    private final TokenClient tokenClient;
    private final TransactionJournalService journalService;
    private final TimeLimiter timeLimiter;
    private final IssuerCircuitBreaker circuitBreaker;
    private final ExecutorService executor;
    private final FaultModeHolder faultModeHolder;
    private final FraudDetectionService fraudDetection;
    private final PaymentMetrics paymentMetrics;
    /** CFL-74 : banque injoignable ou en erreur 5xx. Un refus 4xx est une réponse, le répéter ne sert à rien. */
    private final Retry reversalRetry = Retry.of("issuer-reversal", RetryConfig.custom()
            .maxAttempts(3)
            .waitDuration(Duration.ofMillis(300))
            .retryExceptions(ResourceAccessException.class, HttpServerErrorException.class)
            .build());

    public AuthorizationRoutingService(
            BinRoutingService binRoutingService,
            IssuerClient issuerClient,
            TokenClient tokenClient,
            TransactionJournalService journalService,
            TimeLimiterRegistry timeLimiterRegistry,
            IssuerCircuitBreaker circuitBreaker,
            FaultModeHolder faultModeHolder,
            FraudDetectionService fraudDetection,
            PaymentMetrics paymentMetrics
    ) {
        this.binRoutingService = binRoutingService;
        this.issuerClient = issuerClient;
        this.tokenClient = tokenClient;
        this.journalService = journalService;
        this.timeLimiter = timeLimiterRegistry.timeLimiter(TIMELIMITER_INSTANCE);
        this.circuitBreaker = circuitBreaker;
        this.executor = Executors.newVirtualThreadPerTaskExecutor();
        this.faultModeHolder = faultModeHolder;
        this.fraudDetection = fraudDetection;
        this.paymentMetrics = paymentMetrics;
    }


    /**
     * CFL-45 : un paiement par QR est d'abord converti en paiement par carte, puis suit le chemin commun (BIN,
     * journal, anti-fraude, circuit breaker). La banque ne reçoit pas de CVV : le cryptogramme le remplace.
     */
    public AcquirerAuthorizationResponse authorize(AcquirerAuthorizationRequest request) {
        if (request.wallet() == null) {
            return authorizeCard(request);
        }
        TokenClient.Detokenization card = tokenClient.detokenize(request);
        if (!card.accepted()) {
            log.warn("[transactionId={}] Paiement mobile refusé, cryptogramme : {}",
                    request.transactionId(), card.result());
            return refuseWithoutIssuer(request, FRAUD_CODE, FRAUD_MESSAGE);
        }
        return authorizeCard(request.withCard(new AcquirerAuthorizationRequest.CardData(
                card.pan(), card.expiryMonth(), card.expiryYear(), null)));
    }

    private AcquirerAuthorizationResponse authorizeCard(AcquirerAuthorizationRequest request) {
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

        // CFL-44 : après le journal, pour qu'un doublon garde sa réponse et ne compte pas deux fois. Rien n'est
        // parti vers la banque : ni reversal, ni panne pour le circuit breaker. La règle n'est pas dite à A.
        if (fraudDetection.isSuspicious(request)) {
            return refuse(request, FRAUD_CODE, FRAUD_MESSAGE);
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
        // CFL-41 : l'appel est enveloppé dans un TimeLimiter Resilience4j (5 s par défaut).
        // En cas de timeout, on envoie un reversal automatique (motif TIMEOUT) et on répond ANNULEE à A.
        // CFL-42 : le circuit breaker entoure le TimeLimiter, un timeout compte donc comme une panne.
        IssuerAuthorizationResponse issuerResponse;
        Timer.Sample sample = Timer.start();
        try {
            Callable<IssuerAuthorizationResponse> call = buildIssuerCall(issuerService, issuerRequest);
            issuerResponse = circuitBreaker.call(issuerService,
                    () -> timeLimiter.executeFutureSupplier(() -> executor.submit(call)));
        } catch (CallNotPermittedException circuitOpen) {
            // Rien n'est parti vers la banque : aucun reversal à envoyer.
            log.warn("[transactionId={}] Circuit ouvert vers {} : refus immédiat",
                    request.transactionId(), issuerService);
            sample.stop(paymentMetrics.authorizeDurationTimer());
            return refuse(request, NO_ANSWER_CODE, "Banque indisponible, réessayez plus tard");
        } catch (TimeoutException timeout) {
            log.warn("[transactionId={}] Timeout émetteur ({}) — reversal automatique envoyé",
                    request.transactionId(), TIMELIMITER_INSTANCE);
            paymentMetrics.incrementIssuerAuthorizeTimeout();
            sample.stop(paymentMetrics.authorizeDurationTimer());
            return cancelAfterTimeout(request.transactionId(), issuerService,
                    journalResult.entry());
        } catch (Exception wrapped) {
            // TimeLimiter enveloppe parfois TimeoutException dans une ExecutionException.
            Throwable cause = wrapped.getCause();
            if (cause instanceof TimeoutException) {
                log.warn("[transactionId={}] Timeout émetteur (wrapped) — reversal automatique envoyé",
                        request.transactionId());
                paymentMetrics.incrementIssuerAuthorizeTimeout();
                sample.stop(paymentMetrics.authorizeDurationTimer());
                return cancelAfterTimeout(request.transactionId(), issuerService,
                        journalResult.entry());
            }
            sample.stop(paymentMetrics.authorizeDurationTimer());
            throw wrapped instanceof RuntimeException re ? re : new RuntimeException(wrapped);
        }
        sample.stop(paymentMetrics.authorizeDurationTimer());
        return relay(request.transactionId(), issuerResponse);
    }

    /**
     * CFL-43 : l'appel à l'émetteur, avec la panne choisie par l'encadrant. Tout se passe DANS l'appel
     * surveillé par le TimeLimiter : une panne suit donc exactement le même chemin qu'une vraie.
     * <ul>
     *   <li>BANQUE_LENTE : la banque traite la demande mais répond trop tard → timeout, puis reversal ;</li>
     *   <li>REPONSE_PERDUE : la banque a traité la demande, sa réponse n'arrive jamais → reversal aussi ;</li>
     *   <li>BANQUE_INDISPONIBLE : connexion impossible, rien n'est parti → 503 ;</li>
     *   <li>MESSAGE_DUPLIQUE : la même demande part deux fois, la banque ne doit réserver qu'une fois.</li>
     * </ul>
     */
    private Callable<IssuerAuthorizationResponse> buildIssuerCall(
            String issuerService, IssuerAuthorizationRequest issuerRequest) {
        FaultMode mode = faultModeHolder.get();
        if (mode == null) {
            return withCallerContext(() -> issuerClient.authorize(issuerService, issuerRequest));
        }
        log.warn("[transactionId={}] Mode panne actif : {}", issuerRequest.transactionId(), mode);
        return withCallerContext(() -> {
            if (mode == FaultMode.BANQUE_INDISPONIBLE) {
                throw new ResourceAccessException("Banque indisponible (mode panne)");
            }
            IssuerAuthorizationResponse response = issuerClient.authorize(issuerService, issuerRequest);
            switch (mode) {
                case BANQUE_LENTE -> Thread.sleep(SLOW_BANK_DELAY_MS);
                case REPONSE_PERDUE -> throw new TimeoutException("Réponse perdue (mode panne)");
                case MESSAGE_DUPLIQUE -> response = issuerClient.authorize(issuerService, issuerRequest);
                default -> { /* BANQUE_INDISPONIBLE : déjà traité */ }
            }
            return response;
        });
    }

    /**
     * CFL-41 : l'appel part sur un autre thread. Sans recopier le contexte de logs, X-Correlation-Id ne serait
     * plus transmis à C et le paiement ne se suivrait plus de A à C.
     * CFL-63 : même chose pour la trace en cours. Sans elle, l'appel à C ouvrirait une nouvelle trace.
     */
    private static <T> Callable<T> withCallerContext(Callable<T> call) {
        Map<String, String> context = MDC.getCopyOfContextMap();
        return ContextSnapshotFactory.builder().build().captureAll().wrap(() -> {
            if (context != null) {
                MDC.setContextMap(context);
            }
            try {
                return call.call();
            } finally {
                MDC.clear();
            }
        });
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
        return refuse(request, declineCode, message);
    }

    /** Refus décidé par B pour une demande déjà journalisée. */
    private AcquirerAuthorizationResponse refuse(
            AcquirerAuthorizationRequest request, String declineCode, String message) {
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

        if (entry.getIssuerService() == null || maybeUnknownToIssuer(entry)) {
            return buildResponseFromEntry(entry); // refusée par le switch : l'émetteur ne la connaît pas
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
     * CFL-41 : reversal automatique après timeout de l'émetteur.
     * Envoie un reversal (motif TIMEOUT) à C, journalise ANNULEE et renvoie la réponse à A.
     * CFL-74 : trois essais rapprochés, sans risque car C ne libère l'argent qu'une fois par transaction.
     * S'ils échouent, on journalise quand même ANNULEE pour ne pas laisser la transaction bloquée
     * EN_ATTENTE, on remonte l'exception à A (503) et PendingReversalJob prend la suite.
     */
    private AcquirerAuthorizationResponse cancelAfterTimeout(
            UUID transactionId, String issuerService, TransactionJournalEntry entry) {
        try {
            IssuerOperationResponse reversalResponse =
                    reversalRetry.executeSupplier(
                            () -> issuerClient.reverse(issuerService, transactionId, "TIMEOUT"));
            Instant respondedAt = reversalResponse.respondedAt() != null
                    ? reversalResponse.respondedAt() : Instant.now();
            TransactionStatus newStatus = TransactionStatus.fromValue(reversalResponse.transactionStatus());
            journalService.recordResponse(transactionId, newStatus, NO_ANSWER_CODE, null, respondedAt);
            log.info("[transactionId={}] Reversal timeout accepté par l'émetteur : statut={}",
                    transactionId, newStatus);
            return new AcquirerAuthorizationResponse(
                    transactionId,
                    newStatus.name(),
                    NO_ANSWER_CODE,
                    "Banque indisponible — transaction annulée automatiquement",
                    null, false, null,
                    entry.getMaskedPan(),
                    entry.getAmount(), null, null,
                    entry.getCurrency(),
                    respondedAt
            );
        } catch (Exception reversalFailed) {
            log.error("[transactionId={}] Reversal timeout échoué : {}",
                    transactionId, reversalFailed.getMessage());
            Instant now = Instant.now();
            journalService.setReversalPending(transactionId, true);
            journalService.recordResponse(transactionId, TransactionStatus.ANNULEE, NO_ANSWER_CODE, null, now);
            throw reversalFailed instanceof RuntimeException re ? re
                    : new RuntimeException(reversalFailed);
        }
    }

    /**
     * CFL-69 : annulation A→B→C.
     * Traduit le motif A→B en raison B→C, envoie le reversal à l'émetteur,
     * met à jour le journal et renvoie la réponse à A.
     * CFL-41 : si la transaction est déjà ANNULEE (ex. reversal automatique après timeout),
     * on renvoie la réponse conservée sans rappeler l'émetteur (double annulation évitée).
     */
    public AcquirerAuthorizationResponse cancel(UUID transactionId, String reason) {
        TransactionJournalEntry entry = journalService.findByTransactionId(transactionId)
                .orElseThrow(() -> new UnknownTransactionException(transactionId));

        // CFL-41 : court-circuit si déjà ANNULEE (double annulation : timeout puis A).
        if (entry.getStatus() == TransactionStatus.ANNULEE) {
            log.info("[transactionId={}] Annulation ignorée : transaction déjà ANNULEE", transactionId);
            return buildResponseFromEntry(entry);
        }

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

    /**
     * Refus du circuit breaker ou de l'anti-fraude. SUSPICION_FRAUDE peut aussi venir de la banque : le refus
     * étant définitif, le journal donne la même réponse qu'elle.
     */
    private static boolean maybeUnknownToIssuer(TransactionJournalEntry entry) {
        return entry.getStatus() == TransactionStatus.REFUSEE
                && (NO_ANSWER_CODE.equals(entry.getDeclineCode()) || FRAUD_CODE.equals(entry.getDeclineCode()));
    }

    private static String issuerOf(TransactionJournalEntry entry) {
        if (entry.getIssuerService() == null) {
            throw new NoIssuerException(entry.getTransactionId());
        }
        return entry.getIssuerService();
    }
}
