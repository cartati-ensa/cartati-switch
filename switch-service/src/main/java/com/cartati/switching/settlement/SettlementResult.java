package com.cartati.switching.settlement;

import java.time.LocalDate;
import java.util.UUID;

/** Résultat pour un émetteur. {@code sent=false} : fichier conservé, à renvoyer en relançant la journée. */
public record SettlementResult(
        String issuerId, LocalDate settlementDate, String fileName, UUID fileId, boolean sent) {
}
