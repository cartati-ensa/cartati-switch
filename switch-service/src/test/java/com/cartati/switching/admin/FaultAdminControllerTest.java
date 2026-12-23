package com.cartati.switching.admin;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

import com.cartati.switching.controller.SwitchExceptionHandler;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(FaultAdminController.class)
@Import(SwitchExceptionHandler.class)
class FaultAdminControllerTest {

    @Autowired MockMvc mockMvc;
    @MockBean  FaultModeHolder faultModeHolder;

    // ── activate ──────────────────────────────────────────────────────────────

    @Test
    void activate_adminRole_returns200() throws Exception {
        mockMvc.perform(put("/api/v1/admin/failure-mode")
                        .header("X-User-Role", "ADMIN")
                        .param("mode", "BANQUE_LENTE"))
                .andExpect(status().isOk())
                .andExpect(content().string("Mode panne activé : BANQUE_LENTE"));

        verify(faultModeHolder).set(FaultMode.BANQUE_LENTE);
    }

    @Test
    void activate_allModes_accepted() throws Exception {
        for (FaultMode mode : FaultMode.values()) {
            mockMvc.perform(put("/api/v1/admin/failure-mode")
                            .header("X-User-Role", "ADMIN")
                            .param("mode", mode.name()))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void activate_noRole_returns401() throws Exception {
        mockMvc.perform(put("/api/v1/admin/failure-mode")
                        .param("mode", "BANQUE_LENTE"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        verifyNoInteractions(faultModeHolder);
    }

    @Test
    void activate_clientRole_returns403() throws Exception {
        mockMvc.perform(put("/api/v1/admin/failure-mode")
                        .header("X-User-Role", "CLIENT")
                        .param("mode", "BANQUE_LENTE"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        verifyNoInteractions(faultModeHolder);
    }

    @Test
    void activate_merchantRole_returns403() throws Exception {
        mockMvc.perform(put("/api/v1/admin/failure-mode")
                        .header("X-User-Role", "MERCHANT")
                        .param("mode", "BANQUE_INDISPONIBLE"))
                .andExpect(status().isForbidden());

        verifyNoInteractions(faultModeHolder);
    }

    @Test
    void activate_unknownMode_returns400() throws Exception {
        mockMvc.perform(put("/api/v1/admin/failure-mode")
                        .header("X-User-Role", "ADMIN")
                        .param("mode", "INEXISTANT"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void activate_missingParam_returns400() throws Exception {
        mockMvc.perform(put("/api/v1/admin/failure-mode")
                        .header("X-User-Role", "ADMIN"))
                .andExpect(status().isBadRequest());
    }

    // ── deactivate ────────────────────────────────────────────────────────────

    @Test
    void deactivate_adminRole_returns200() throws Exception {
        mockMvc.perform(delete("/api/v1/admin/failure-mode")
                        .header("X-User-Role", "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(content().string("Mode panne désactivé"));

        verify(faultModeHolder).clear();
    }

    @Test
    void deactivate_noRole_returns401() throws Exception {
        mockMvc.perform(delete("/api/v1/admin/failure-mode"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        verifyNoInteractions(faultModeHolder);
    }

    @Test
    void deactivate_clientRole_returns403() throws Exception {
        mockMvc.perform(delete("/api/v1/admin/failure-mode")
                        .header("X-User-Role", "CLIENT"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        verifyNoInteractions(faultModeHolder);
    }

    // ── état ──────────────────────────────────────────────────────────────────

    @Test
    void current_adminReadsTheActiveMode_othersCannot() throws Exception {
        when(faultModeHolder.get()).thenReturn(FaultMode.REPONSE_PERDUE);
        mockMvc.perform(get("/api/v1/admin/failure-mode").header("X-User-Role", "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("REPONSE_PERDUE"));
        mockMvc.perform(get("/api/v1/admin/failure-mode")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/admin/failure-mode").header("X-User-Role", "AGENT"))
                .andExpect(status().isForbidden());
    }
}
