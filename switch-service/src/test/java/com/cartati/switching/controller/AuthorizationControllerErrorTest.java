package com.cartati.switching.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cartati.switching.routing.AuthorizationRoutingService;
import com.cartati.switching.routing.UnknownTransactionException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

/**
 * CFL-48 (point 3) : les routes du switch traduisent correctement les erreurs (404/400/409/503),
 * sans devenir des 500 systématiques, et sans exposer le corps distant. Ce test cible le contrôleur
 * et le relais d'erreurs (le test consommateur IssuerClient ne couvre pas ce contrôleur).
 */
@WebMvcTest(AuthorizationController.class)
@Import(SwitchExceptionHandler.class)
class AuthorizationControllerErrorTest {

    private static final String ID = "11111111-1111-1111-1111-111111111111";

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private AuthorizationRoutingService routingService;

    @Test
    void unknownTransactionOnGetReturns404() throws Exception {
        when(routingService.getState(any(UUID.class)))
                .thenThrow(new UnknownTransactionException(UUID.fromString(ID)));

        mockMvc.perform(get("/api/v1/authorizations/" + ID))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TRANSACTION_NOT_FOUND"));
    }

    /** CFL-74, piège « montant décimal » : 150.5 centimes est refusé, jamais tronqué à 150. */
    @Test
    void decimalAmountReturns400WithoutReachingTheBank() throws Exception {
        mockMvc.perform(post("/api/v1/authorizations/" + ID + "/capture")
                        .header("X-Transaction-Id", ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":150.5}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(routingService);
    }

    @Test
    void malformedOtpReturns400() throws Exception {
        mockMvc.perform(post("/api/v1/authorizations/" + ID + "/otp")
                        .header("X-Transaction-Id", ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"otp\":\"12\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void headerPathMismatchReturns400() throws Exception {
        mockMvc.perform(post("/api/v1/authorizations/" + ID + "/otp")
                        .header("X-Transaction-Id", "22222222-2222-2222-2222-222222222222")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"otp\":\"482913\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void issuerConflictIsRelayedAs409() throws Exception {
        when(routingService.submitOtp(any(UUID.class), any(String.class)))
                .thenThrow(HttpClientErrorException.create(
                        HttpStatus.CONFLICT, "Conflict", HttpHeaders.EMPTY, new byte[0], null));

        mockMvc.perform(post("/api/v1/authorizations/" + ID + "/otp")
                        .header("X-Transaction-Id", ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"otp\":\"482913\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
    }

    @Test
    void issuerServerErrorBecomes503() throws Exception {
        when(routingService.submitOtp(any(UUID.class), any(String.class)))
                .thenThrow(HttpServerErrorException.create(
                        HttpStatus.INTERNAL_SERVER_ERROR, "boom", HttpHeaders.EMPTY, new byte[0], null));

        mockMvc.perform(post("/api/v1/authorizations/" + ID + "/otp")
                        .header("X-Transaction-Id", ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"otp\":\"482913\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));
    }

    @Test
    void issuerUnreachableBecomes503() throws Exception {
        when(routingService.submitOtp(any(UUID.class), any(String.class)))
                .thenThrow(new ResourceAccessException("timeout"));

        mockMvc.perform(post("/api/v1/authorizations/" + ID + "/otp")
                        .header("X-Transaction-Id", ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"otp\":\"482913\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));
    }

    @Test
    void issuerAmountExceededKeepsItsContractCode() throws Exception {
        byte[] body = "{\"title\":\"Amount exceeded\",\"code\":\"AMOUNT_EXCEEDED\"}".getBytes();
        when(routingService.capture(any(UUID.class), org.mockito.ArgumentMatchers.anyLong()))
                .thenThrow(HttpClientErrorException.create(
                        HttpStatus.CONFLICT, "Conflict", HttpHeaders.EMPTY, body, null));

        mockMvc.perform(post("/api/v1/authorizations/" + ID + "/capture")
                        .header("X-Transaction-Id", ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":999900}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AMOUNT_EXCEEDED"));
    }

    @Test
    void authorizationWithoutMerchantReturns400BeforeAnyRouting() throws Exception {
        mockMvc.perform(post("/api/v1/authorizations")
                        .header("X-Transaction-Id", ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"transactionId\":\"" + ID + "\",\"amount\":100,\"currency\":\"MAD\","
                                + "\"channel\":\"ECOMMERCE\",\"requestedAt\":\"2026-12-14T10:15:30Z\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        org.mockito.Mockito.verifyNoInteractions(routingService);
    }
}
