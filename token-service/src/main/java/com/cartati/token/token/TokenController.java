package com.cartati.token.token;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** CFL-45 : la banque échange un PAN contre un token. Route interne, non exposée par la Gateway. */
@RestController
@RequestMapping("/api/v1/tokens")
public class TokenController {

    private final TokenService tokenService;

    public TokenController(TokenService tokenService) {
        this.tokenService = tokenService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public TokenResponse tokenize(@Valid @RequestBody TokenizeRequest request) {
        CardToken created = tokenService.tokenize(request.pan(), request.expiryMonth(), request.expiryYear());
        return new TokenResponse(created.getToken(), created.getMaskedPan(),
                created.getExpiryMonth(), created.getExpiryYear());
    }

    public record TokenizeRequest(
            @NotNull @Pattern(regexp = "[0-9]{16}") String pan,
            @Min(1) @Max(12) int expiryMonth,
            @Min(2026) @Max(2099) int expiryYear
    ) {
        /** Règle commune n° 8 : jamais de PAN dans un log, même par erreur. */
        @Override
        public String toString() {
            return "TokenizeRequest[redacted]";
        }
    }

    public record TokenResponse(String token, String maskedPan, int expiryMonth, int expiryYear) {
    }
}
