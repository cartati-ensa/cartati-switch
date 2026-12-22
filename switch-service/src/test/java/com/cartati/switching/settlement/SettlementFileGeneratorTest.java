package com.cartati.switching.settlement;

import com.cartati.switching.journal.TransactionJournalEntry;
import com.cartati.switching.journal.TransactionStatus;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SettlementFileGeneratorTest {

    private static final Path EXAMPLE =
            Path.of("../contracts/examples/CARTATI_SETTLEMENT_issuer-service_20261214_001.csv");
    private static final UUID FILE_ID = UUID.fromString("0c9e5a1b-7d2f-4e3a-9b8c-6d5e4f3a2b1c");
    private static final LocalDate DAY = LocalDate.parse("2026-12-14");
    private static final Instant GENERATED_AT = Instant.parse("2026-12-15T00:05:00Z");

    private final SettlementFileGenerator generator = new SettlementFileGenerator();

    private static TransactionJournalEntry transaction(
            String id, long amount, String maskedPan, String merchantId, String terminalId,
            String authorizationCode, String authorizedAt) {
        Instant at = Instant.parse(authorizedAt);
        TransactionJournalEntry entry = TransactionJournalEntry.newRequest(UUID.fromString(id), amount, "MAD",
                "ECOMMERCE", "497010", maskedPan, merchantId, terminalId, "issuer-service", at, at);
        entry.applyResponse(TransactionStatus.AUTORISEE, null, authorizationCode, at);
        return entry;
    }

    private static SettlementDetail capture(TransactionJournalEntry transaction, long amount, String at) {
        return new SettlementDetail(SettlementMovement.capture(transaction.getTransactionId(), amount,
                TransactionStatus.CAPTUREE, Instant.parse(at)), transaction);
    }

    /** Le contrat CFL-24 fait foi : on doit retrouver exactement son fichier d'exemple. */
    @Test
    void reproducesTheContractExample() throws IOException {
        TransactionJournalEntry first = transaction("3f6c1a52-8e4b-4d1f-9a7e-2b5c6d7e8f90", 12550L,
                "497010******7890", "M-0001", "WEB-01", "A1B2C3", "2026-12-14T10:15:31Z");
        TransactionJournalEntry second = transaction("7a1d9c3e-0b2f-4e6a-8d5c-1f2e3a4b5c6d", 4000L,
                "497010******1234", "M-0001", "TPE-02", "K7P2Q9", "2026-12-14T10:20:01Z");
        TransactionJournalEntry third = transaction("b2c4e6f8-1a3b-4c5d-8e7f-9a0b1c2d3e4f", 10500L,
                "497010******5566", "M-0002", "WEB-01", "Z9X8Y7", "2026-12-14T14:41:12Z");
        SettlementDetail refund = new SettlementDetail(SettlementMovement.refund(first.getTransactionId(),
                UUID.fromString("9b8a7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d"), 5000L,
                TransactionStatus.CAPTUREE, Instant.parse("2026-12-14T20:30:00Z")), first);

        String csv = generator.generate("issuer-service", DAY, GENERATED_AT, FILE_ID, List.of(
                capture(first, 12550L, "2026-12-14T18:02:10Z"),
                capture(second, 4000L, "2026-12-14T10:20:05Z"),
                capture(third, 10500L, "2026-12-14T14:45:00Z"),
                refund));

        // Git peut extraire l'exemple en CRLF sous Windows ; le contrat impose \n.
        String expected = Files.readString(EXAMPLE).replace("\r\n", "\n").stripTrailing();
        assertEquals(expected, csv.stripTrailing());
        assertTrue(csv.endsWith("\n"));
        assertFalse(csv.contains("\r"));
    }

    @Test
    void emptyDayStillHasHeaderAndTrailer() {
        assertEquals("H;1.0;issuer-service;2026-12-14;2026-12-15T00:05:00Z;" + FILE_ID + "\nT;0;0;0;0;0;0\n",
                generator.generate("issuer-service", DAY, GENERATED_AT, FILE_ID, List.of()));
    }

    /** Réponse d'autorisation perdue : la capture reste dans le fichier et dans les totaux. */
    @Test
    void missingAuthorizationKeepsTheLineWithReceptionDateAndEmptyCode() {
        Instant receivedAt = Instant.parse("2026-12-14T10:15:30Z");
        TransactionJournalEntry transaction = TransactionJournalEntry.newRequest(
                UUID.fromString("3f6c1a52-8e4b-4d1f-9a7e-2b5c6d7e8f90"), 100L, "MAD", "ECOMMERCE", "497010",
                "497010******7890", "M-0001", "WEB-01", "issuer-service", receivedAt, receivedAt);

        List<String> lines = generator.generateBody(
                List.of(capture(transaction, 100L, "2026-12-14T18:02:10Z"))).lines().toList();

        String[] fields = lines.get(0).split(";", -1);
        assertEquals("", fields[5]);
        assertEquals("2026-12-14T10:15:30Z", fields[13]);
        assertEquals("T;1;1;100;0;0;100", lines.get(1));
    }

    @Test
    void datesHaveNoFractionAndTextCannotAddAColumn() {
        TransactionJournalEntry transaction = transaction("3f6c1a52-8e4b-4d1f-9a7e-2b5c6d7e8f90", 100L,
                "497010******7890", "M;1\nD", null, "A1B2C3", "2026-12-14T10:15:31.123456Z");

        String detail = generator.generateBody(
                List.of(capture(transaction, 100L, "2026-12-14T18:02:10.987654Z"))).lines().findFirst().orElseThrow();

        String[] fields = detail.split(";", -1);
        assertEquals(15, fields.length);
        assertEquals("M_1_D", fields[8]);
        assertEquals("", fields[9]);
        assertEquals("2026-12-14T10:15:31Z", fields[13]);
        assertEquals("2026-12-14T18:02:10Z", fields[14]);
    }
}
