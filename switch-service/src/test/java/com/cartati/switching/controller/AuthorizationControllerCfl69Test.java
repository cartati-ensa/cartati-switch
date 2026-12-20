package com.cartati.switching.controller;

import com.cartati.switching.routing.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * CFL-69 : tests des endpoints /cancel, /capture, /refunds du controller.
 * Couvre : cas nominal (200), header/path mismatch (400), body invalide (400),
 * transaction introuvable (404).
 */
@WebMvcTest(AuthorizationController.class)
@Import(SwitchExceptionHandler.class)
class AuthorizationControllerCfl69Test {

    private static final String ID      = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String OTHER   = "cccccccc-cccc-cccc-cccc-cccccccccccc";
    private static final UUID   TX_UUID = UUID.fromString(ID);

    @Autowired MockMvc mockMvc;
    @MockBean  AuthorizationRoutingService routingService;

    private AcquirerAuthorizationResponse okResponse(String status) {
        return new AcquirerAuthorizationResponse(
                TX_UUID, status, null, null, null,
                false, null, "497010******7890",
                12550L, null, null, "MAD", Instant.now());
    }

    // ── cancel ────────────────────────────────────────────────────────────────

    @Test
    void cancel_nominal_returns200() throws Exception {
        when(routingService.cancel(eq(TX_UUID), eq("MERCHANT_CANCEL")))
                .thenReturn(okResponse("ANNULEE"));

        mockMvc.perform(post("/api/v1/authorizations/" + ID + "/cancel")
                        .header("X-Transaction-Id", ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"MERCHANT_CANCEL\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ANNULEE"));
    }

    @Test
    void cancel_headerMismatch_returns400() throws Exception {
        mockMvc.perform(post("/api/v1/authorizations/" + ID + "/cancel")
                        .header("X-Transaction-Id", OTHER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"MERCHANT_CANCEL\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void cancel_blankReason_returns400() throws Exception {
        mockMvc.perform(post("/api/v1/authorizations/" + ID + "/cancel")
                        .header("X-Transaction-Id", ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void cancel_unknownTransaction_returns404() throws Exception {
        when(routingService.cancel(eq(TX_UUID), any()))
                .thenThrow(new UnknownTransactionException(TX_UUID));

        mockMvc.perform(post("/api/v1/authorizations/" + ID + "/cancel")
                        .header("X-Transaction-Id", ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"MERCHANT_CANCEL\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TRANSACTION_NOT_FOUND"));
    }

    // ── capture ───────────────────────────────────────────────────────────────

    @Test
    void capture_nominal_returns200() throws Exception {
        when(routingService.capture(eq(TX_UUID), eq(12550L)))
                .thenReturn(okResponse("CAPTUREE"));

        mockMvc.perform(post("/api/v1/authorizations/" + ID + "/capture")
                        .header("X-Transaction-Id", ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":12550}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CAPTUREE"));
    }

    @Test
    void capture_headerMismatch_returns400() throws Exception {
        mockMvc.perform(post("/api/v1/authorizations/" + ID + "/capture")
                        .header("X-Transaction-Id", OTHER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":12550}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void capture_zeroAmount_returns400() throws Exception {
        mockMvc.perform(post("/api/v1/authorizations/" + ID + "/capture")
                        .header("X-Transaction-Id", ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":0}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void capture_unknownTransaction_returns404() throws Exception {
        when(routingService.capture(eq(TX_UUID), anyLong()))
                .thenThrow(new UnknownTransactionException(TX_UUID));

        mockMvc.perform(post("/api/v1/authorizations/" + ID + "/capture")
                        .header("X-Transaction-Id", ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":12550}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TRANSACTION_NOT_FOUND"));
    }

    // ── refunds ───────────────────────────────────────────────────────────────

    private static final String REFUND_ID = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";

    @Test
    void refund_nominal_returns200() throws Exception {
        RefundResponse refundResp = new RefundResponse(
                TX_UUID, UUID.fromString(REFUND_ID),
                "ACCEPTE", null, 5000L, "REMBOURSEE", 5000L, Instant.now());
        when(routingService.refund(eq(TX_UUID), eq(UUID.fromString(REFUND_ID)), eq(5000L)))
                .thenReturn(refundResp);

        mockMvc.perform(post("/api/v1/authorizations/" + ID + "/refunds")
                        .header("X-Transaction-Id", ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refundId\":\"" + REFUND_ID + "\",\"amount\":5000}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refundStatus").value("ACCEPTE"))
                .andExpect(jsonPath("$.transactionStatus").value("REMBOURSEE"));
    }

    @Test
    void refund_headerMismatch_returns400() throws Exception {
        mockMvc.perform(post("/api/v1/authorizations/" + ID + "/refunds")
                        .header("X-Transaction-Id", OTHER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refundId\":\"" + REFUND_ID + "\",\"amount\":5000}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void refund_missingRefundId_returns400() throws Exception {
        mockMvc.perform(post("/api/v1/authorizations/" + ID + "/refunds")
                        .header("X-Transaction-Id", ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":5000}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void refund_zeroAmount_returns400() throws Exception {
        mockMvc.perform(post("/api/v1/authorizations/" + ID + "/refunds")
                        .header("X-Transaction-Id", ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refundId\":\"" + REFUND_ID + "\",\"amount\":0}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void refund_unknownTransaction_returns404() throws Exception {
        when(routingService.refund(eq(TX_UUID), any(), anyLong()))
                .thenThrow(new UnknownTransactionException(TX_UUID));

        mockMvc.perform(post("/api/v1/authorizations/" + ID + "/refunds")
                        .header("X-Transaction-Id", ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refundId\":\"" + REFUND_ID + "\",\"amount\":5000}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TRANSACTION_NOT_FOUND"));
    }
}
