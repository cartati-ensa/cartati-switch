package com.cartati.switching.admin;

import com.cartati.switching.settlement.SettlementJob;
import com.cartati.switching.settlement.SettlementResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(SettlementAdminController.class)
class SettlementAdminControllerTest {

    private static final LocalDate DAY = LocalDate.parse("2026-12-14");

    @Autowired private MockMvc mockMvc;
    @MockBean private SettlementJob settlementJob;

    private static List<SettlementResult> result(boolean sent) {
        return List.of(new SettlementResult("issuer-service", DAY,
                "CARTATI_SETTLEMENT_issuer-service_20261214_001.csv", UUID.randomUUID(), sent));
    }

    @Test
    void withoutDateRunsYesterday() throws Exception {
        when(settlementJob.yesterday()).thenReturn(DAY);
        when(settlementJob.run(DAY)).thenReturn(result(true));

        mockMvc.perform(post("/api/v1/admin/settlements"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].settlementDate").value("2026-12-14"))
                .andExpect(jsonPath("$[0].sent").value(true));
    }

    @Test
    void unsentFileIsReportedAs503() throws Exception {
        when(settlementJob.run(DAY)).thenReturn(result(false));

        mockMvc.perform(post("/api/v1/admin/settlements").param("date", "2026-12-14"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$[0].sent").value(false));
    }

    @Test
    void invalidOrFutureDateIsReportedAs400() throws Exception {
        mockMvc.perform(post("/api/v1/admin/settlements").param("date", "14/12/2026"))
                .andExpect(status().isBadRequest());

        when(settlementJob.run(any())).thenThrow(new IllegalArgumentException("date must not be in the future"));
        mockMvc.perform(post("/api/v1/admin/settlements").param("date", "2999-01-01"))
                .andExpect(status().isBadRequest());
    }
}
