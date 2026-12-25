package com.cartati.token.cryptogram;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.UUID;

public interface PaymentCryptogramRepository extends JpaRepository<PaymentCryptogram, String> {

    /**
     * Contrôle et utilisation en une seule requête : si deux paiements présentent le même cryptogramme au même
     * instant, la base n'en laisse passer qu'un (1 ligne modifiée), l'autre reçoit 0.
     */
    @Modifying(clearAutomatically = true)
    @Query("""
            update PaymentCryptogram c
               set c.usedAt = :now, c.usedByTransaction = :transactionId,
                   c.usedByMerchant = :merchantId, c.usedByTerminal = :terminalId
             where c.cryptogramHash = :hash and c.token = :token and c.usedAt is null and c.expiresAt > :now
            """)
    int consume(@Param("hash") String hash, @Param("token") String token, @Param("now") Instant now,
                @Param("transactionId") UUID transactionId, @Param("merchantId") String merchantId,
                @Param("terminalId") String terminalId);
}
