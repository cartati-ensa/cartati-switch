package com.cartati.switching.journal;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface TransactionJournalRepository extends JpaRepository<TransactionJournalEntry, Long> {

    Optional<TransactionJournalEntry> findByTransactionId(UUID transactionId);

    boolean existsByTransactionId(UUID transactionId);
}