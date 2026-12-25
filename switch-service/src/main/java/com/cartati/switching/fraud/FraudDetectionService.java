package com.cartati.switching.fraud;

import com.cartati.switching.common.PanMasker;
import com.cartati.switching.journal.TransactionJournalRepository;
import com.cartati.switching.routing.AcquirerAuthorizationRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;

/**
 * CFL-44 : trois règles simples, vérifiées avant d'appeler la banque. La règle déclenchée est écrite dans les
 * logs : la banque renvoie aussi SUSPICION_FRAUDE (CVV faux), le code seul ne dit donc pas qui a refusé.
 */
@Service
public class FraudDetectionService {

    private static final Logger log = LoggerFactory.getLogger(FraudDetectionService.class);

    private final FraudProperties properties;
    private final TransactionJournalRepository journal;

    public FraudDetectionService(FraudProperties properties, TransactionJournalRepository journal) {
        this.properties = properties;
        this.journal = journal;
    }

    /** À appeler une fois la demande journalisée : elle fait partie des paiements comptés. */
    public boolean isSuspicious(AcquirerAuthorizationRequest request) {
        return unusualAmount(request) || unexpectedCountry(request) || tooFrequent(request);
    }

    private boolean unusualAmount(AcquirerAuthorizationRequest request) {
        if (request.amount() <= properties.getMaxAmountCents()) {
            return false;
        }
        log.warn("[transactionId={}] Anti-fraude, règle MONTANT : {} centimes, maximum {}",
                request.transactionId(), request.amount(), properties.getMaxAmountCents());
        return true;
    }

    private boolean unexpectedCountry(AcquirerAuthorizationRequest request) {
        String country = request.merchant().country();
        if (country == null || country.isBlank()) {
            // Champ facultatif du contrat A→B : son absence n'est pas une preuve de fraude.
            log.warn("[transactionId={}] Anti-fraude : pays du commerçant absent, règle PAYS non vérifiée",
                    request.transactionId());
            return false;
        }
        if (properties.getAllowedCountries().stream().anyMatch(country.trim()::equalsIgnoreCase)) {
            return false;
        }
        // La valeur reçue n'est pas recopiée dans les logs : c'est un texte libre envoyé par l'appelant.
        log.warn("[transactionId={}] Anti-fraude, règle PAYS : pays hors de la liste {}",
                request.transactionId(), properties.getAllowedCountries());
        return true;
    }

    /**
     * Tous les essais comptent, même refusés : tester une carte volée produit surtout des refus. Le journal ne
     * garde que le PAN masqué : deux cartes de même BIN et mêmes 4 derniers chiffres sont comptées ensemble.
     */
    private boolean tooFrequent(AcquirerAuthorizationRequest request) {
        String maskedPan = PanMasker.mask(request.card().pan());
        long payments = journal.countByMaskedPanAndReceivedAtAfter(
                maskedPan, Instant.now().minus(properties.getWindow()));
        if (payments <= properties.getMaxPayments()) {
            return false;
        }
        log.warn("[transactionId={}] Anti-fraude, règle FREQUENCE : {} paiements en {} s pour la carte {}, maximum {}",
                request.transactionId(), payments, properties.getWindow().toSeconds(), maskedPan,
                properties.getMaxPayments());
        return true;
    }
}
