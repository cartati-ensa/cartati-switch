package com.cartati.token.cryptogram;

import com.cartati.token.cryptogram.CryptogramController.AttemptView;
import com.cartati.token.cryptogram.CryptogramController.CryptogramResponse;
import com.cartati.token.cryptogram.CryptogramController.DetokenizeRequest;
import com.cartati.token.cryptogram.CryptogramController.DetokenizeResponse;
import com.cartati.token.cryptogram.CryptogramController.Use;
import com.cartati.token.token.CardToken;
import com.cartati.token.token.TokenService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** CFL-45 : cryptogrammes à usage unique. Un QR photographié puis présenté une seconde fois est refusé. */
@Service
public class CryptogramService {

    private static final Logger log = LoggerFactory.getLogger(CryptogramService.class);

    private final TokenService tokenService;
    private final PaymentCryptogramRepository cryptograms;
    private final CryptogramAttemptRepository attempts;
    private final Duration validity;
    private final SecureRandom random = new SecureRandom();

    public CryptogramService(TokenService tokenService, PaymentCryptogramRepository cryptograms,
                             CryptogramAttemptRepository attempts,
                             @Value("${cartati.token.cryptogram-validity:2m}") Duration validity) {
        this.tokenService = tokenService;
        this.cryptograms = cryptograms;
        this.attempts = attempts;
        this.validity = validity;
    }

    @Transactional
    public CryptogramResponse issue(String token) {
        tokenService.find(token); // 404 si le token n'existe pas
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        String cryptogram = HexFormat.of().withUpperCase().formatHex(bytes);
        Instant expiresAt = Instant.now().plus(validity);
        cryptograms.save(new PaymentCryptogram(hash(cryptogram), token, expiresAt));
        return new CryptogramResponse(token, cryptogram, expiresAt);
    }

    /** Vérifie le cryptogramme, le consomme, et seulement alors rend le PAN au switch. */
    @Transactional
    public DetokenizeResponse detokenize(DetokenizeRequest request) {
        String hash = hash(request.cryptogram());
        Instant now = Instant.now();
        CryptogramResult result = CryptogramResult.ACCEPTE;
        boolean firstUse = cryptograms.consume(hash, request.token(), now, request.transactionId(),
                request.merchantId(), request.terminalId()) == 1;
        if (!firstUse) {
            PaymentCryptogram known = cryptograms.findById(hash)
                    .filter(c -> c.getToken().equals(request.token())).orElse(null);
            if (known == null) {
                result = CryptogramResult.INCONNU;
            } else if (known.getUsedAt() == null) {
                result = CryptogramResult.EXPIRE;
            } else if (!sameUse(known, request)) {
                result = CryptogramResult.REJEU;
                log.warn("[transactionId={}] Cryptogramme rejoué par merchantId={}, terminalId={} ; déjà utilisé le {} "
                                + "par transactionId={}, merchantId={}, terminalId={}",
                        request.transactionId(), request.merchantId(), request.terminalId(), known.getUsedAt(),
                        known.getUsedByTransaction(), known.getUsedByMerchant(), known.getUsedByTerminal());
            } else {
                // Le switch renvoie le même paiement (réponse perdue) : ce n'est pas un rejeu.
                log.info("[transactionId={}] Même paiement renvoyé : même réponse", request.transactionId());
            }
        }
        if (firstUse || result != CryptogramResult.ACCEPTE) {
            attempts.save(new CryptogramAttempt(hash, request.transactionId(), request.merchantId(),
                    request.terminalId(), result, now));
            log.info("[transactionId={}] Contrôle du cryptogramme : {}", request.transactionId(), result);
        }
        if (result != CryptogramResult.ACCEPTE) {
            return new DetokenizeResponse(result, null, null, null);
        }
        CardToken card = tokenService.find(request.token());
        return new DetokenizeResponse(result, tokenService.revealPan(card), card.getExpiryMonth(), card.getExpiryYear());
    }

    /** Explique un paiement mobile : qui a présenté le cryptogramme et quand, et qui l'avait utilisé avant. */
    @Transactional(readOnly = true)
    public List<AttemptView> explain(UUID transactionId) {
        return attempts.findByTransactionIdOrderById(transactionId).stream()
                .map(attempt -> new AttemptView(attempt.getResult(),
                        new Use(attempt.getTransactionId(), attempt.getMerchantId(), attempt.getTerminalId(),
                                attempt.getAttemptedAt()),
                        attempt.getResult() == CryptogramResult.REJEU ? firstUse(attempt) : null))
                .toList();
    }

    private Use firstUse(CryptogramAttempt attempt) {
        return cryptograms.findById(attempt.getCryptogramHash())
                .map(c -> new Use(c.getUsedByTransaction(), c.getUsedByMerchant(), c.getUsedByTerminal(), c.getUsedAt()))
                .orElse(null);
    }

    private static boolean sameUse(PaymentCryptogram known, DetokenizeRequest request) {
        return request.transactionId().equals(known.getUsedByTransaction())
                && request.merchantId().equals(known.getUsedByMerchant())
                && Objects.equals(request.terminalId(), known.getUsedByTerminal());
    }

    /** Le cryptogramme est aléatoire (128 bits) : une simple empreinte suffit, elle ne se devine pas. */
    private static String hash(String cryptogram) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(cryptogram.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
