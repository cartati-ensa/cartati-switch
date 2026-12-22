package com.cartati.switching.settlement;

import com.cartati.switching.routing.BinRoutingProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** CFL-61 : prépare et conserve les fichiers d'une journée. Aucun appel à Kafka ici. */
@Service
public class SettlementFileService {

    private static final Logger log = LoggerFactory.getLogger(SettlementFileService.class);

    private final SettlementMovementRepository movementRepository;
    private final SettlementFileRepository fileRepository;
    private final SettlementFileGenerator generator;
    private final BinRoutingProperties routingProperties;
    private final Clock clock;

    public SettlementFileService(
            SettlementMovementRepository movementRepository,
            SettlementFileRepository fileRepository,
            SettlementFileGenerator generator,
            BinRoutingProperties routingProperties,
            Clock clock
    ) {
        this.movementRepository = movementRepository;
        this.fileRepository = fileRepository;
        this.generator = generator;
        this.routingProperties = routingProperties;
        this.clock = clock;
    }

    /** Un fichier par émetteur, même sans mouvement : C sait ainsi que la journée est vide, pas perdue. */
    @Transactional
    public List<SettlementFile> prepare(LocalDate settlementDate) {
        List<SettlementFile> files = new ArrayList<>();
        movementsByIssuer(settlementDate).forEach((issuerId, details) ->
                files.add(reuseOrCreate(issuerId, settlementDate, latestFile(issuerId, settlementDate), details)));
        return files;
    }

    /**
     * Rattrapage d'une journée passée : seulement ce qui reste à envoyer. Une capture relancée après minuit
     * porte la date de la veille ; son fichier est alors corrigé (numéro suivant). Un fichier resté bloqué
     * par une panne de Kafka est aussi repris. Une journée sans fichier ni mouvement est laissée de côté.
     */
    @Transactional
    public List<SettlementFile> prepareCatchUp(LocalDate settlementDate) {
        List<SettlementFile> files = new ArrayList<>();
        movementsByIssuer(settlementDate).forEach((issuerId, details) -> {
            SettlementFile latest = latestFile(issuerId, settlementDate);
            if (latest == null && details.isEmpty()) {
                return;
            }
            SettlementFile file = reuseOrCreate(issuerId, settlementDate, latest, details);
            if (file.getSentAt() == null) {
                files.add(file);
            }
        });
        return files;
    }

    private Map<String, List<SettlementDetail>> movementsByIssuer(LocalDate settlementDate) {
        Instant from = settlementDate.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant to = settlementDate.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();

        Map<String, List<SettlementDetail>> byIssuer = new TreeMap<>();
        routingProperties.getBinToIssuer().values()
                .forEach(issuerId -> byIssuer.putIfAbsent(issuerId, new ArrayList<>()));
        for (SettlementDetail detail : movementRepository.findDetails(from, to)) {
            byIssuer.computeIfAbsent(detail.transaction().getIssuerService(), issuerId -> new ArrayList<>())
                    .add(detail);
        }

        return byIssuer;
    }

    private SettlementFile latestFile(String issuerId, LocalDate settlementDate) {
        return fileRepository
                .findFirstByIssuerIdAndSettlementDateOrderBySequenceNumberDesc(issuerId, settlementDate)
                .orElse(null);
    }

    /**
     * Mêmes mouvements : on reprend le même fichier (même fileId), que C ignorera s'il l'a déjà traité.
     * Mouvements différents : fichier corrigé, donc numéro suivant (settlement-file-format.md, section 3).
     */
    private SettlementFile reuseOrCreate(String issuerId, LocalDate settlementDate, SettlementFile latest,
                                         List<SettlementDetail> details) {
        if (latest != null && latest.body().equals(generator.generateBody(details))) {
            return latest;
        }
        details.forEach(SettlementFileService::warnIfIncomplete);
        int sequenceNumber = latest == null ? 1 : latest.getSequenceNumber() + 1;
        UUID fileId = UUID.randomUUID();
        Instant now = clock.instant();
        return fileRepository.save(new SettlementFile(fileId, issuerId, settlementDate, sequenceNumber,
                generator.generate(issuerId, settlementDate, now, fileId, details), now));
    }

    /** Réponse d'autorisation jamais reçue : l'argent a bougé, on garde la ligne mais on le signale. */
    private static void warnIfIncomplete(SettlementDetail detail) {
        if (detail.transaction().getAuthorizationCode() == null || detail.transaction().getAuthorizedAt() == null) {
            log.warn("[transactionId={}] Compensation incomplète : code d'autorisation présent={}, "
                            + "date d'autorisation présente={}",
                    detail.movement().getTransactionId(),
                    detail.transaction().getAuthorizationCode() != null,
                    detail.transaction().getAuthorizedAt() != null);
        }
    }

    @Transactional
    public void markSent(Long id) {
        fileRepository.findById(id)
                .orElseThrow(() -> new IllegalStateException("Fichier de compensation absent : " + id))
                .markSent(clock.instant());
    }
}
