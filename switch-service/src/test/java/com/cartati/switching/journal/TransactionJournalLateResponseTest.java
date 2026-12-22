package com.cartati.switching.journal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.cartati.switching.routing.AcquirerAuthorizationRequest;
import com.cartati.switching.routing.AcquirerAuthorizationRequest.CardData;
import com.cartati.switching.routing.AcquirerAuthorizationRequest.MerchantData;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;

/**
 * CFL-48 (point 1) : une réponse EN_ATTENTE enregistrée APRÈS une décision finale ne doit jamais
 * rétrograder le journal. Test déterministe (séquence d'appels, sans sleep de synchronisation).
 */
@DataJpaTest
@Import(TransactionJournalService.class)
class TransactionJournalLateResponseTest {

    @Autowired
    private TransactionJournalService journalService;

    @Autowired
    private TransactionJournalRepository repository;

    private AcquirerAuthorizationRequest request(UUID id) {
        return new AcquirerAuthorizationRequest(
                id, 12550L, "MAD", "ECOMMERCE",
                new CardData("4970101234567890", 9, 2028, "123"),
                new MerchantData("M-0001", "Boutique Démo", "WEB-01", "5411", "MA"),
                Instant.parse("2026-12-14T10:15:30Z"));
    }

    @Test
    void latePendingResponseDoesNotDowngradeFinalDecision() {
        UUID id = UUID.randomUUID();
        journalService.recordRequest(request(id), "issuer-service"); // EN_ATTENTE initial

        // Décision finale enregistrée (ex. soumission OTP correcte)
        JournalDecision confirmed = journalService.recordResponse(
                id, TransactionStatus.AUTORISEE, null, "A1B2C3", Instant.parse("2026-12-14T10:15:31Z"));
        assertEquals(TransactionStatus.AUTORISEE, confirmed.status());

        // Réponse EN_ATTENTE tardive (lecture d'état lente) : doit être ignorée
        JournalDecision late = journalService.recordResponse(
                id, TransactionStatus.EN_ATTENTE, null, null, Instant.parse("2026-12-14T10:15:32Z"));

        assertEquals(TransactionStatus.AUTORISEE, late.status());
        assertEquals("A1B2C3", late.authorizationCode());
        assertEquals(TransactionStatus.AUTORISEE,
                repository.findByTransactionId(id).orElseThrow().getStatus());
    }

    /** Sinon une lecture d'état lente ferait disparaître un paiement capturé du fichier de compensation. */
    @Test
    void lateAuthorizationDoesNotDowngradeCaptureOrCancellation() {
        for (TransactionStatus advanced : new TransactionStatus[] {
                TransactionStatus.CAPTUREE, TransactionStatus.REMBOURSEE, TransactionStatus.ANNULEE}) {
            UUID id = UUID.randomUUID();
            journalService.recordRequest(request(id), "issuer-service");
            journalService.recordResponse(id, TransactionStatus.AUTORISEE, null, "A1B2C3", Instant.now());
            journalService.recordResponse(id, advanced, null, null, Instant.now());

            JournalDecision late = journalService.recordResponse(
                    id, TransactionStatus.AUTORISEE, null, "A1B2C3", Instant.now());

            assertEquals(advanced, late.status());
            assertEquals(advanced, repository.findByTransactionId(id).orElseThrow().getStatus());
        }
    }

    /** Réponse d'autorisation perdue : la capture confirmée par l'émetteur est quand même journalisée. */
    @Test
    void missedAuthorizationResponseDoesNotBlockTheCapture() {
        UUID id = UUID.randomUUID();
        journalService.recordRequest(request(id), "issuer-service");

        assertEquals(TransactionStatus.CAPTUREE,
                journalService.recordResponse(id, TransactionStatus.CAPTUREE, null, null, Instant.now()).status());
    }
}
