package com.cartati.switching.settlement;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SettlementJobTest {

    private static final Instant NOW = Instant.parse("2026-12-15T00:05:00Z");
    private static final LocalDate DAY = LocalDate.parse("2026-12-14");

    @Mock private SettlementFileService fileService;
    @Mock private SettlementPublisher publisher;

    private SettlementJob job;

    @BeforeEach
    void setUp() {
        job = new SettlementJob(fileService, publisher, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static SettlementFile file(String issuerId) {
        return new SettlementFile(UUID.randomUUID(), issuerId, DAY, 1, "H\nT\n", NOW);
    }

    @Test
    void nightlyRunSettlesThePreviousDay() throws Exception {
        SettlementFile file = file("issuer-service");
        when(fileService.prepare(DAY)).thenReturn(List.of(file));

        job.runNightly();

        verify(publisher).publish(file);
        verify(fileService).markSent(any());
    }

    @Test
    void scheduleIsFivePastMidnightUtc() throws NoSuchMethodException {
        Scheduled scheduled = SettlementJob.class.getMethod("runNightly").getAnnotation(Scheduled.class);
        assertEquals("UTC", scheduled.zone());
        String cron = scheduled.cron().replaceAll("^\\$\\{[^:]+:(.*)}$", "$1");
        assertEquals(ZonedDateTime.parse("2026-12-15T00:05:00Z"),
                CronExpression.parse(cron).next(ZonedDateTime.parse("2026-12-14T12:00:00Z")));
    }

    @Test
    void kafkaFailureForOneIssuerDoesNotBlockTheOthers() throws Exception {
        SettlementFile failing = file("bank-a");
        SettlementFile working = file("bank-b");
        when(fileService.prepare(DAY)).thenReturn(List.of(failing, working));
        doThrow(new IllegalStateException("Kafka indisponible")).when(publisher).publish(failing);

        List<SettlementResult> results = job.run(DAY);

        assertFalse(results.get(0).sent());
        assertTrue(results.get(1).sent());
        verify(fileService, times(1)).markSent(any());
    }

    @Test
    void nightlyRunChecksTheSixDaysBeforeYesterdayEvenIfOneFails() throws Exception {
        SettlementFile corrected = file("issuer-service");
        when(fileService.prepare(DAY)).thenThrow(new IllegalStateException("base indisponible"));
        when(fileService.prepareCatchUp(any())).thenReturn(List.of());
        when(fileService.prepareCatchUp(LocalDate.parse("2026-12-08"))).thenReturn(List.of(corrected));

        job.runNightly();

        for (int i = 1; i <= 6; i++) {
            verify(fileService).prepareCatchUp(DAY.minusDays(i));
        }
        verify(fileService, times(6)).prepareCatchUp(any());
        verify(publisher).publish(corrected);
    }

    @Test
    void futureDayIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> job.run(DAY.plusDays(2)));
        verifyNoInteractions(fileService, publisher);
    }
}
