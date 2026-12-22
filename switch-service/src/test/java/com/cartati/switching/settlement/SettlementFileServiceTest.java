package com.cartati.switching.settlement;

import com.cartati.switching.journal.TransactionJournalService;
import com.cartati.switching.journal.TransactionStatus;
import com.cartati.switching.routing.AcquirerAuthorizationRequest;
import com.cartati.switching.routing.AcquirerAuthorizationRequest.CardData;
import com.cartati.switching.routing.AcquirerAuthorizationRequest.MerchantData;
import com.cartati.switching.routing.BinRoutingProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest
@Import({TransactionJournalService.class, SettlementFileService.class, SettlementFileGenerator.class,
        SettlementFileServiceTest.Config.class})
class SettlementFileServiceTest {

    private static final LocalDate DAY = LocalDate.parse("2026-12-14");
    private static final Instant NOW = Instant.parse("2026-12-15T00:05:00Z");

    @TestConfiguration
    static class Config {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }

        @Bean
        BinRoutingProperties binRoutingProperties() {
            BinRoutingProperties properties = new BinRoutingProperties();
            // Deux BIN, un seul émetteur : un seul fichier attendu.
            properties.setBinToIssuer(Map.of("400000", "issuer-service", "400001", "issuer-service"));
            return properties;
        }
    }

    @Autowired private TransactionJournalService journalService;
    @Autowired private SettlementFileService fileService;
    @Autowired private SettlementFileRepository fileRepository;

    private UUID transactionId;

    @BeforeEach
    void authorizedPayment() {
        transactionId = authorize("issuer-service");
    }

    private UUID authorize(String issuerService) {
        UUID id = UUID.randomUUID();
        journalService.recordRequest(new AcquirerAuthorizationRequest(id, 12550L, "MAD", "ECOMMERCE",
                new CardData("4000001234567899", 9, 2028, "123"),
                new MerchantData("M-0001", "Boutique", "WEB-01", "5411", "MA"),
                Instant.parse("2026-12-14T10:15:30Z")), issuerService);
        journalService.recordResponse(id, TransactionStatus.AUTORISEE, null, "A1B2C3",
                Instant.parse("2026-12-14T10:15:31Z"));
        return id;
    }

    private void capture(UUID id, String at) {
        journalService.recordCapture(id, TransactionStatus.CAPTUREE, 12550L, Instant.parse(at));
    }

    private void refund(String at) {
        journalService.recordRefund(transactionId, UUID.randomUUID(), TransactionStatus.CAPTUREE, 5000L,
                Instant.parse(at));
    }

    private static String trailer(SettlementFile file) {
        return file.getContent().lines().reduce((first, second) -> second).orElseThrow();
    }

    @Test
    void dayGoesFromMidnightIncludedToNextMidnightExcluded() {
        capture(transactionId, "2026-12-14T00:00:00Z");
        refund("2026-12-14T23:59:59.999Z");
        refund("2026-12-15T00:00:00Z");

        List<SettlementFile> files = fileService.prepare(DAY);

        assertEquals(1, files.size());
        assertEquals("CARTATI_SETTLEMENT_issuer-service_20261214_001.csv", files.get(0).fileName());
        assertEquals("T;2;1;12550;1;5000;7550", trailer(files.get(0)));
        assertEquals("T;1;0;0;1;5000;-5000", trailer(fileService.prepare(DAY.plusDays(1)).get(0)));
        assertFalse(files.get(0).getContent().contains("4000001234567899"));
    }

    @Test
    void authorizedButNotCapturedPaymentGivesAnEmptyFile() {
        assertEquals("T;0;0;0;0;0;0", trailer(fileService.prepare(DAY).get(0)));
    }

    @Test
    void eachIssuerOnlyReceivesItsOwnMovements() {
        capture(transactionId, "2026-12-14T18:00:00Z");
        UUID other = authorize("other-bank");
        capture(other, "2026-12-14T18:00:00Z");

        List<SettlementFile> files = fileService.prepare(DAY);

        assertEquals(List.of("issuer-service", "other-bank"),
                files.stream().map(SettlementFile::getIssuerId).toList());
        assertTrue(files.get(0).getContent().contains(transactionId.toString()));
        assertFalse(files.get(0).getContent().contains(other.toString()));
    }

    @Test
    void sameMovementsReuseTheFileAndNewOnesIncrementTheSequence() {
        capture(transactionId, "2026-12-14T18:00:00Z");
        SettlementFile first = fileService.prepare(DAY).get(0);
        SettlementFile again = fileService.prepare(DAY).get(0);
        assertEquals(first.getFileId(), again.getFileId());
        assertEquals(1, fileRepository.count());

        refund("2026-12-14T20:00:00Z");
        SettlementFile corrected = fileService.prepare(DAY).get(0);
        assertEquals("CARTATI_SETTLEMENT_issuer-service_20261214_002.csv", corrected.fileName());
        assertNotEquals(first.getFileId(), corrected.getFileId());
    }

    /** Remarque de relecture : capture relancée à 00:10, avec la date de la veille donnée par l'émetteur. */
    @Test
    void movementRecordedAfterTheFileWasSentIsCaughtUpOnce() {
        fileService.markSent(fileService.prepare(DAY).get(0).getId());
        assertTrue(fileService.prepareCatchUp(DAY).isEmpty());

        capture(transactionId, "2026-12-14T23:59:50Z");
        List<SettlementFile> late = fileService.prepareCatchUp(DAY);

        assertEquals(1, late.size());
        assertEquals("CARTATI_SETTLEMENT_issuer-service_20261214_002.csv", late.get(0).fileName());
        assertEquals("T;1;1;12550;0;0;12550", trailer(late.get(0)));
        fileService.markSent(late.get(0).getId());
        assertTrue(fileService.prepareCatchUp(DAY).isEmpty());
    }

    @Test
    void catchUpRetriesAnUnsentFileButIgnoresADayWithNothing() {
        SettlementFile unsent = fileService.prepare(DAY).get(0);

        assertEquals(List.of(unsent.getFileId()),
                fileService.prepareCatchUp(DAY).stream().map(SettlementFile::getFileId).toList());
        assertTrue(fileService.prepareCatchUp(DAY.minusDays(1)).isEmpty());
    }

    @Test
    void sentDateIsKept() {
        SettlementFile file = fileService.prepare(DAY).get(0);
        assertNull(file.getSentAt());

        fileService.markSent(file.getId());

        assertEquals(NOW, fileRepository.findById(file.getId()).orElseThrow().getSentAt());
    }
}
