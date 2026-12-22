package com.cartati.switching.settlement;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.Optional;

public interface SettlementFileRepository extends JpaRepository<SettlementFile, Long> {

    Optional<SettlementFile> findFirstByIssuerIdAndSettlementDateOrderBySequenceNumberDesc(
            String issuerId, LocalDate settlementDate);
}
