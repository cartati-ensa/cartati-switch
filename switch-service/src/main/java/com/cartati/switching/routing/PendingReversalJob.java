package com.cartati.switching.routing;

import com.cartati.switching.journal.TransactionJournalEntry;
import com.cartati.switching.journal.TransactionJournalService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * CFL-74 : annulations que la banque n'a pas reçues. Sans cette tâche, le client garderait de l'argent bloqué
 * sur un paiement que tout le monde croit annulé. Les renvoyer est sans risque : l'émetteur ne libère le
 * montant qu'une fois par transaction, et répond NOTHING_TO_REVERSE s'il n'a jamais reçu le paiement.
 */
@Component
public class PendingReversalJob {

    private static final Logger log = LoggerFactory.getLogger(PendingReversalJob.class);

    private final TransactionJournalService journalService;
    private final IssuerClient issuerClient;

    public PendingReversalJob(TransactionJournalService journalService, IssuerClient issuerClient) {
        this.journalService = journalService;
        this.issuerClient = issuerClient;
    }

    @Scheduled(
            initialDelayString = "${cartati.switch.reversal-retry-delay-ms:60000}",
            fixedDelayString = "${cartati.switch.reversal-retry-delay-ms:60000}")
    public void resend() {
        Set<String> unreachable = new HashSet<>();
        for (TransactionJournalEntry entry : journalService.pendingReversals()) {
            UUID transactionId = entry.getTransactionId();
            String issuer = entry.getIssuerService();
            if (unreachable.contains(issuer)) {
                continue; // une banque muette ne retarde pas les autres
            }
            try {
                String result = issuerClient.reverse(issuer, transactionId, "TIMEOUT").result();
                journalService.setReversalPending(transactionId, false);
                log.info("[transactionId={}] Annulation enfin confirmée par {} : {}", transactionId, issuer, result);
            } catch (HttpClientErrorException refused) {
                // La banque a répondu : la même demande recevrait toujours le même refus.
                journalService.setReversalPending(transactionId, false);
                log.error("[transactionId={}] Annulation refusée par {} ({}) : à vérifier à la main",
                        transactionId, issuer, refused.getStatusCode().value());
            } catch (RuntimeException stillDown) {
                unreachable.add(issuer);
                log.warn("[transactionId={}] {} toujours injoignable, annulation relancée plus tard",
                        transactionId, issuer);
            }
        }
    }
}
