package com.cartati.switching.journal;

import com.cartati.switching.common.PanMasker;
import com.cartati.switching.routing.AcquirerAuthorizationRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;


@Service
public class TransactionJournalService {

    private static final Logger log = LoggerFactory.getLogger(TransactionJournalService.class);

    private final TransactionJournalRepository repository;

    public TransactionJournalService(TransactionJournalRepository repository) {
        this.repository = repository;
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
        TransactionJournalEntry entry = repository.findByTransactionIdForUpdate(transactionId)
                .orElseThrow(() -> new IllegalStateException(
                        "Transaction absente du journal : " + transactionId));

        boolean alreadyTerminal = entry.getStatus() != TransactionStatus.EN_ATTENTE;
        if (alreadyTerminal && status == TransactionStatus.EN_ATTENTE) {
            // Réponse EN_ATTENTE tardive : on conserve la décision finale déjà enregistrée.
            log.info("[transactionId={}] Réponse EN_ATTENTE tardive ignorée (statut conservé={})",
                    transactionId, entry.getStatus());
        } else {
            entry.applyResponse(status, declineCode, authorizationCode, respondedAt);
            log.info("[transactionId={}] Réponse journalisée : statut={}, codeRefus={}",
                    transactionId, status, declineCode);
        }
        return new JournalDecision(entry.getStatus(), entry.getDeclineCode(), entry.getAuthorizationCode(),
                entry.getMaskedPan(), entry.getAmount(), entry.getCurrency(), entry.getRespondedAt());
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
     *
     * @return l'entrée existante ou nouvellement créée, avec un flag {@code alreadyExists}
     *         pour que l'appelant sache s'il s'agit d'un doublon.
     */
    @Transactional
    public IdempotentJournalResult findOrRecordRequest(
            AcquirerAuthorizationRequest request, String issuerService) {
        return repository.findByTransactionId(request.transactionId())
                .map(existing -> new IdempotentJournalResult(existing, true))
                .orElseGet(() -> {
                    TransactionJournalEntry created = recordRequest(request, issuerService);
                    return new IdempotentJournalResult(created, false);
                });
    }

    /** CFL-40 : résultat de findOrRecordRequest — entrée + flag doublon. */
    public record IdempotentJournalResult(TransactionJournalEntry entry, boolean alreadyExists) {}
}