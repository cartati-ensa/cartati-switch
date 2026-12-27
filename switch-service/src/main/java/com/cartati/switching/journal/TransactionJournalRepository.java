package com.cartati.switching.journal;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TransactionJournalRepository extends JpaRepository<TransactionJournalEntry, Long> {

    Optional<TransactionJournalEntry> findByTransactionId(UUID transactionId);

    boolean existsByTransactionId(UUID transactionId);

    /** CFL-44 : paiements récents d'une carte, pour la règle de fréquence de l'anti-fraude. */
    long countByMaskedPanAndReceivedAtAfter(String maskedPan, Instant since);

    /** CFL-74 : annulations à relancer, les plus anciennes d'abord. */
    List<TransactionJournalEntry> findTop50ByReversalPendingTrueOrderByIdAsc();

    /** CFL-48 : verrou pessimiste pour sérialiser l'enregistrement des réponses (anti-rétrogradation tardive). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from TransactionJournalEntry e where e.transactionId = :transactionId")
    Optional<TransactionJournalEntry> findByTransactionIdForUpdate(@Param("transactionId") UUID transactionId);
}