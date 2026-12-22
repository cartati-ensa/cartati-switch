package com.cartati.switching.settlement;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface SettlementMovementRepository extends JpaRepository<SettlementMovement, Long> {

    boolean existsByOperationKey(String operationKey);

    List<SettlementMovement> findByTransactionIdOrderById(UUID transactionId);

    /** Mouvements de la période [from, to[ : {@code to} est exclu, un mouvement n'est donc compté qu'un jour. */
    @Query("""
            select new com.cartati.switching.settlement.SettlementDetail(m, e)
            from SettlementMovement m join TransactionJournalEntry e on e.transactionId = m.transactionId
            where m.movementAt >= :from and m.movementAt < :to
            order by m.movementAt, m.id
            """)
    List<SettlementDetail> findDetails(@Param("from") Instant from, @Param("to") Instant to);
}
