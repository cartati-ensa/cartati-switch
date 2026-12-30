package com.cartati.switching.journal;

import com.cartati.switching.notification.PaymentEvent;
import com.cartati.switching.common.PanMasker;
import com.cartati.switching.routing.AcquirerAuthorizationRequest;
import com.cartati.switching.settlement.SettlementMovement;
import com.cartati.switching.settlement.SettlementMovementRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;


@Service
public class TransactionJournalService {

    private static final Logger log = LoggerFactory.getLogger(TransactionJournalService.class);

    private final TransactionJournalRepository repository;
    private final SettlementMovementRepository movementRepository;
    private final ApplicationEventPublisher events;

    public TransactionJournalService(
            TransactionJournalRepository repository,
            SettlementMovementRepository movementRepository,
            ApplicationEventPublisher events
    ) {
        this.repository = repository;
        this.movementRepository = movementRepository;
        this.events = events;
    }


    @Transactional
    public TransactionJournalEntry recordRequest(AcquirerAuthorizationRequest request, String issuerService) {
        String pan = request.card() != null ? request.card().pan() : null;
        String merchantId = request.merchant() != null ? request.merchant().merchantId() : null;
        String terminalId = request.merchant() != null ? request.merchant().terminalId() : null;

        TransactionJournalEntry entry = TransactionJournalEntry.newRequest(
                request.transactionId(),
                request.amount(),
                request.currency(),
                request.channel(),
                PanMasker.bin(pan),
                PanMasker.mask(pan),
                merchantId,
                terminalId,
                issuerService,
                request.requestedAt(),
                Instant.now()
        );

        TransactionJournalEntry saved = repository.saveAndFlush(entry);

        log.info("[transactionId={}] Demande journalisée : statut={}, bin={}, montant={} {}, émetteur={}",
                saved.getTransactionId(), saved.getStatus(), saved.getBin(),
                saved.getAmount(), saved.getCurrency(), saved.getIssuerService());
        return saved;
    }


    /**
     * CFL-48 : enregistrement garde-fou de la décision, au point de persistance et en transaction courte
     * (aucun appel réseau sous verrou). Verrou pessimiste + relecture : une réponse {@code EN_ATTENTE}
     * arrivée tardivement ne rétrograde jamais une décision finale déjà conservée (AUTORISEE/REFUSEE/…).
     * Renvoie un instantané cohérent avec l'état réellement persisté.
     */
    @Transactional
    public JournalDecision recordResponse(
            UUID transactionId,
            TransactionStatus status,
            String declineCode,
            String authorizationCode,
            Instant respondedAt
    ) {
        return recordResponse(transactionId, status, declineCode, authorizationCode, respondedAt, null);
    }

    /** CFL-40 : variante qui conserve l'échéance de l'OTP, pour rendre la même réponse à un doublon. */
    @Transactional
    public JournalDecision recordResponse(
            UUID transactionId,
            TransactionStatus status,
            String declineCode,
            String authorizationCode,
            Instant respondedAt,
            Instant otpExpiresAt
    ) {
        TransactionJournalEntry entry = repository.findByTransactionIdForUpdate(transactionId)
                .orElseThrow(() -> new IllegalStateException(
                        "Transaction absente du journal : " + transactionId));

        if (!entry.getStatus().canMoveTo(status)) {
            // Réponse tardive : on conserve l'état plus avancé déjà enregistré.
            log.info("[transactionId={}] Réponse {} tardive ignorée (statut conservé={})",
                    transactionId, status, entry.getStatus());
        } else {
            TransactionStatus previous = entry.getStatus();
            entry.applyResponse(status, declineCode, authorizationCode, respondedAt, otpExpiresAt);
            if (previous != status) {
                notifyCardholder(entry);
            }
            log.info("[transactionId={}] Réponse journalisée : statut={}, codeRefus={}",
                    transactionId, status, declineCode);
        }
        return new JournalDecision(entry.getStatus(), entry.getDeclineCode(), entry.getAuthorizationCode(),
                entry.getMaskedPan(), entry.getAmount(), entry.getCurrency(), entry.getRespondedAt());
    }


    /** CFL-74 : note qu'une annulation reste à confirmer par la banque, ou qu'elle l'est enfin. */
    @Transactional
    public void setReversalPending(UUID transactionId, boolean pending) {
        repository.findByTransactionIdForUpdate(transactionId)
                .orElseThrow(() -> new IllegalStateException("Transaction absente du journal : " + transactionId))
                .setReversalPending(pending);
    }

    @Transactional(readOnly = true)
    public List<TransactionJournalEntry> pendingReversals() {
        return repository.findTop50ByReversalPendingTrueOrderByIdAsc();
    }

    /**
     * CFL-61 : capture acceptée par l'émetteur. Le statut et le mouvement à compenser sont enregistrés
     * dans la même transaction : l'un n'existe jamais sans l'autre.
     */
    @Transactional
    public JournalDecision recordCapture(
            UUID transactionId, TransactionStatus status, long amount, Instant respondedAt) {
        JournalDecision decision = recordResponse(transactionId, status, null, null, respondedAt);
        saveOnce(SettlementMovement.capture(transactionId, amount, status, respondedAt));
        return decision;
    }

    /** CFL-61 : remboursement accepté par l'émetteur (même principe que {@link #recordCapture}). */
    @Transactional
    public JournalDecision recordRefund(
            UUID transactionId, UUID refundId, TransactionStatus status, long amount, Instant respondedAt) {
        JournalDecision decision = recordResponse(transactionId, status, null, null, respondedAt);
        if (saveOnce(SettlementMovement.refund(transactionId, refundId, amount, status, respondedAt))) {
            events.publishEvent(PaymentEvent.ofRefund(
                    transactionId, refundId, amount, decision.currency(), respondedAt));
        }
        return decision;
    }

    /** CFL-30 : envoyé à Kafka après la validation en base (PaymentEventPublisher). */
    private void notifyCardholder(TransactionJournalEntry entry) {
        PaymentEvent event = PaymentEvent.ofDecision(entry);
        if (event != null && entry.getIssuerService() != null) {
            events.publishEvent(event);
        }
    }

    /**
     * L'émetteur renvoie la même réponse positive à une demande répétée : on ne compte le mouvement qu'une
     * fois. Le verrou pris par recordResponse évite que deux demandes simultanées passent ce contrôle.
     */
    private boolean saveOnce(SettlementMovement movement) {
        if (movementRepository.existsByOperationKey(movement.getOperationKey())) {
            log.info("[transactionId={}] Mouvement {} déjà enregistré, ignoré",
                    movement.getTransactionId(), movement.getMovementType());
            return false;
        }
        movementRepository.save(movement);
        log.info("[transactionId={}] Mouvement à compenser : type={}, montant={}, refundId={}",
                movement.getTransactionId(), movement.getMovementType(),
                movement.getAmount(), movement.getRefundId());
        return true;
    }


    @Transactional(readOnly = true)
    public Optional<TransactionJournalEntry> findByTransactionId(UUID transactionId) {
        return repository.findByTransactionId(transactionId);
    }

    /**
     * CFL-40 : idempotence sur l'autorisation.
     * Si le transactionId est déjà dans le journal (doublon), retourne l'entrée existante
     * sans rien persister — l'appelant doit court-circuiter l'appel à C.
     * Sinon, crée et persiste une nouvelle entrée EN_ATTENTE (chemin nominal).
     * Même transactionId avec un contenu différent : {@link IdempotencyConflictException} (409).
     * Deux premières demandes simultanées : la contrainte d'unicité fait échouer la seconde
     * ({@code DataIntegrityViolationException}) ; l'appelant rappelle alors cette méthode.
     *
     * @return l'entrée existante ou nouvellement créée, avec un flag {@code alreadyExists}
     *         pour que l'appelant sache s'il s'agit d'un doublon.
     */
    @Transactional
    public IdempotentJournalResult findOrRecordRequest(
            AcquirerAuthorizationRequest request, String issuerService) {
        return repository.findByTransactionId(request.transactionId())
                .map(existing -> {
                    if (!sameContent(existing, request)) {
                        throw new IdempotencyConflictException(request.transactionId());
                    }
                    return new IdempotentJournalResult(existing, true);
                })
                .orElseGet(() -> {
                    TransactionJournalEntry created = recordRequest(request, issuerService);
                    return new IdempotentJournalResult(created, false);
                });
    }

    /** Compare ce que le journal conserve de la demande (jamais le PAN complet ni le CVV). */
    private static boolean sameContent(TransactionJournalEntry existing, AcquirerAuthorizationRequest request) {
        String pan = request.card() != null ? request.card().pan() : null;
        String merchantId = request.merchant() != null ? request.merchant().merchantId() : null;
        return existing.getAmount() == request.amount()
                && Objects.equals(existing.getCurrency(), request.currency())
                && Objects.equals(existing.getChannel(), request.channel())
                && Objects.equals(existing.getMaskedPan(), PanMasker.mask(pan))
                && Objects.equals(existing.getMerchantId(), merchantId);
    }

    /** CFL-40 : résultat de findOrRecordRequest — entrée + flag doublon. */
    public record IdempotentJournalResult(TransactionJournalEntry entry, boolean alreadyExists) {}
}