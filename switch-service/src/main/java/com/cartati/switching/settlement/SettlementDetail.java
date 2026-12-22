package com.cartati.switching.settlement;

import com.cartati.switching.journal.TransactionJournalEntry;

/** Un mouvement et sa transaction : tout ce qu'il faut pour écrire une ligne « D ». */
public record SettlementDetail(SettlementMovement movement, TransactionJournalEntry transaction) {
}
