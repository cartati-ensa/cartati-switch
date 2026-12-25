package com.cartati.token.token;

import com.cartati.token.exception.UnknownTokenException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;

/** CFL-45 : PAN → token (la banque) et token → PAN (le switch, après contrôle du cryptogramme). */
@Service
public class TokenService {

    private final CardTokenRepository repository;
    private final PanCipher cipher;
    private final SecureRandom random = new SecureRandom();

    public TokenService(CardTokenRepository repository, PanCipher cipher) {
        this.repository = repository;
        this.cipher = cipher;
    }

    /** Token tiré au hasard : il ne se calcule pas à partir du PAN. Chaque appel en crée un nouveau. */
    @Transactional
    public CardToken tokenize(String pan, int expiryMonth, int expiryYear) {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        String token = "tok_" + HexFormat.of().formatHex(bytes);
        String maskedPan = pan.substring(0, 6) + "******" + pan.substring(12);
        return repository.save(new CardToken(
                token, cipher.encrypt(pan, token), maskedPan, expiryMonth, expiryYear, Instant.now()));
    }

    @Transactional(readOnly = true)
    public CardToken find(String token) {
        return repository.findById(token).orElseThrow(UnknownTokenException::new);
    }

    public String revealPan(CardToken cardToken) {
        return cipher.decrypt(cardToken.getEncryptedPan(), cardToken.getToken());
    }
}
