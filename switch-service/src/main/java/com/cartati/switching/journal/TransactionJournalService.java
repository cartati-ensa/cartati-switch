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


    @Transactional
    public TransactionJournalEntry recordResponse(
            UUID transactionId,
            TransactionStatus status,
            String declineCode,
            String authorizationCode,
            Instant respondedAt
    ) {
        TransactionJournalEntry entry = repository.findByTransactionId(transactionId)
                .orElseThrow(() -> new IllegalStateException(
                        "Transaction absente du journal : " + transactionId));

        entry.applyResponse(status, declineCode, authorizationCode, respondedAt);

        log.info("[transactionId={}] Réponse journalisée : statut={}, codeRefus={}",
                transactionId, status, declineCode);
        return entry;
    }


    @Transactional(readOnly = true)
    public Optional<TransactionJournalEntry> findByTransactionId(UUID transactionId) {
        return repository.findByTransactionId(transactionId);
    }
}