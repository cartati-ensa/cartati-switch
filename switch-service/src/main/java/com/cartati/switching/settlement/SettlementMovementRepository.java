package com.cartati.switching.settlement;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface SettlementMovementRepository extends JpaRepository<SettlementMovement, Long> {

    boolean existsByOperationKey(String operationKey);

    List<SettlementMovement> findByTransactionIdOrderById(UUID transactionId);
}
