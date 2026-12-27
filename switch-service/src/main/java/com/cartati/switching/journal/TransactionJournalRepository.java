package com.cartati.switching.journal;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TransactionJournalRepository extends JpaRepository<TransactionJournalEntry, Long> {

    Optional<TransactionJournalEntry> findByTransactionId(UUID transactionId);

    boolean existsByTransactionId(UUID transactionId);

    /** CFL-44 : paiements récents d'une carte, pour la règle de fréquence de l'anti-fraude. */
    long countByMaskedPanAndReceivedAtAfter(String maskedPan, Instant since);

    /** CFL-75 : derniers paiements d'une carte, pour comparer le nouveau à ses habitudes. */
    List<TransactionJournalEntry> findTop200ByMaskedPanAndReceivedAtAfterOrderByReceivedAtDesc(
            String maskedPan, Instant since);

    /** CFL-75 : cartes différentes refusées par la banque chez un même commerçant. */
    @Query("""
            select count(distinct e.maskedPan) from TransactionJournalEntry e
            where e.merchantId = :merchantId and e.receivedAt > :since
              and e.status = com.cartati.switching.journal.TransactionStatus.REFUSEE
              and e.issuerService is not null and e.declineCode <> 'BANQUE_INDISPONIBLE'
              and (e.riskScore is null or e.riskScore < :threshold)""")
    long countCardsRefusedAt(
            @Param("merchantId") String merchantId, @Param("since") Instant since, @Param("threshold") int threshold);

    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update TransactionJournalEntry e set e.riskScore = :score, e.riskSignals = :signals
            where e.transactionId = :transactionId""")
    void saveRisk(
            @Param("transactionId") UUID transactionId, @Param("score") int score, @Param("signals") String signals);

    /** CFL-74 : annulations à relancer, les plus anciennes d'abord. */
    List<TransactionJournalEntry> findTop50ByReversalPendingTrueOrderByIdAsc();

    /** CFL-48 : verrou pessimiste pour sérialiser l'enregistrement des réponses (anti-rétrogradation tardive). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from TransactionJournalEntry e where e.transactionId = :transactionId")
    Optional<TransactionJournalEntry> findByTransactionIdForUpdate(@Param("transactionId") UUID transactionId);
}