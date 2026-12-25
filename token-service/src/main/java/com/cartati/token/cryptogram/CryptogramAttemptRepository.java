package com.cartati.token.cryptogram;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface CryptogramAttemptRepository extends JpaRepository<CryptogramAttempt, Long> {

    List<CryptogramAttempt> findByTransactionIdOrderById(UUID transactionId);
}
