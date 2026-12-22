package com.cartati.switching.settlement;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/** CFL-61 : compensation d'une journée, lancée chaque nuit ou à la main (SettlementAdminController). */
@Service
public class SettlementJob {

    private static final Logger log = LoggerFactory.getLogger(SettlementJob.class);

    /** Nombre de journées revérifiées avant la veille : avec elle, les 7 derniers jours. */
    static final int CATCH_UP_DAYS = 6;

    private final SettlementFileService fileService;
    private final SettlementPublisher publisher;
    private final Clock clock;

    public SettlementJob(SettlementFileService fileService, SettlementPublisher publisher, Clock clock) {
        this.fileService = fileService;
        this.publisher = publisher;
        this.clock = clock;
    }

    /**
     * 00:05 UTC : la veille d'abord, puis les journées précédentes, au cas où un mouvement serait arrivé
     * après l'envoi de leur fichier. Une erreur sur une journée n'empêche pas les autres.
     */
    @Scheduled(cron = "${cartati.switch.settlement.cron:0 5 0 * * *}", zone = "UTC")
    public void runNightly() {
        LocalDate yesterday = yesterday();
        runSafely(yesterday, () -> sendAll(fileService.prepare(yesterday)));
        for (int i = 1; i <= CATCH_UP_DAYS; i++) {
            LocalDate day = yesterday.minusDays(i);
            runSafely(day, () -> sendAll(fileService.prepareCatchUp(day)));
        }
    }

    private static void runSafely(LocalDate day, Runnable settlement) {
        try {
            settlement.run();
        } catch (RuntimeException failure) {
            log.error("Compensation du {} en échec, nouvel essai la nuit prochaine", day, failure);
        }
    }

    public LocalDate yesterday() {
        return today().minusDays(1);
    }

    /**
     * Relancer une journée est sans risque : même fichier si rien n'a changé, sinon numéro suivant.
     * La journée en cours est acceptée pour la démo ; la nuit suivante enverra le fichier complet.
     */
    public List<SettlementResult> run(LocalDate settlementDate) {
        if (settlementDate.isAfter(today())) {
            throw new IllegalArgumentException("date must not be in the future");
        }
        return sendAll(fileService.prepare(settlementDate));
    }

    private List<SettlementResult> sendAll(List<SettlementFile> files) {
        List<SettlementResult> results = new ArrayList<>();
        for (SettlementFile file : files) {
            results.add(new SettlementResult(file.getIssuerId(), file.getSettlementDate(), file.fileName(),
                    file.getFileId(), send(file)));
        }
        return results;
    }

    /** Un échec pour un émetteur n'empêche pas l'envoi aux autres. */
    private boolean send(SettlementFile file) {
        try {
            publisher.publish(file);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            log.error("Envoi du fichier {} interrompu", file.fileName());
            return false;
        } catch (Exception failure) {
            log.error("Fichier {} non envoyé à Kafka : repris la nuit prochaine, ou en relançant la journée",
                    file.fileName(), failure);
            return false;
        }
        fileService.markSent(file.getId());
        log.info("Fichier de compensation envoyé : {} (fileId={})", file.fileName(), file.getFileId());
        return true;
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
