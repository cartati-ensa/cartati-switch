package com.cartati.token.cryptogram;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** CFL-45 : routes internes, non exposées par la Gateway (contrat : contracts/tokenization.md). */
@RestController
@RequestMapping("/api/v1")
public class CryptogramController {

    private final CryptogramService cryptogramService;

    public CryptogramController(CryptogramService cryptogramService) {
        this.cryptogramService = cryptogramService;
    }

    /** La banque demande un cryptogramme pour afficher un QR sur le téléphone. */
    @PostMapping("/tokens/{token}/cryptograms")
    @ResponseStatus(HttpStatus.CREATED)
    public CryptogramResponse issue(@PathVariable String token) {
        return cryptogramService.issue(token);
    }

    /** Le switch échange token + cryptogramme contre le PAN. Un refus est une réponse 200, comme les refus métier. */
    @PostMapping("/detokenizations")
    public DetokenizeResponse detokenize(@Valid @RequestBody DetokenizeRequest request) {
        return cryptogramService.detokenize(request);
    }

    /** « Par qui et quand » : les présentations de cryptogramme faites par un paiement. */
    @GetMapping("/cryptogram-attempts/{transactionId}")
    public List<AttemptView> explain(@PathVariable UUID transactionId) {
        return cryptogramService.explain(transactionId);
    }

    public record CryptogramResponse(String token, String cryptogram, Instant expiresAt) {
        @Override
        public String toString() {
            return "CryptogramResponse[redacted]";
        }
    }

    public record DetokenizeRequest(
            @NotBlank @Size(min = 8, max = 64) String token,
            @NotBlank @Size(min = 8, max = 64) String cryptogram,
            @NotNull UUID transactionId,
            @NotBlank @Size(max = 32) String merchantId,
            @Size(max = 32) String terminalId
    ) {
        @Override
        public String toString() {
            return "DetokenizeRequest[transactionId=" + transactionId + ", wallet redacted]";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DetokenizeResponse(CryptogramResult result, String pan, Integer expiryMonth, Integer expiryYear) {
        @Override
        public String toString() {
            return "DetokenizeResponse[result=" + result + ", card redacted]";
        }
    }

    public record Use(UUID transactionId, String merchantId, String terminalId, Instant at) {
    }

    /** {@code firstUse} n'est rempli que pour un rejeu. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AttemptView(CryptogramResult result, Use presentedBy, Use firstUse) {
    }
}
