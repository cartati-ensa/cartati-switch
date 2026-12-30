package com.cartati.switching.notification;

import com.cartati.switching.journal.TransactionJournalEntry;

import java.time.Instant;
import java.util.UUID;

/**
 * CFL-30 : ce que le porteur doit apprendre sur son paiement (contracts/kafka-topics.md). Aucune donnée de carte :
 * la banque retrouve la carte et le client avec le transactionId.
 *
 * @param eventId clé unique : un message reçu deux fois ne donne qu'une notification
 * @param amount  en centimes
 */
public record PaymentEvent(
        String eventId,
        Type type,
        UUID transactionId,
        String declineCode,
        long amount,
        String currency,
        Instant occurredAt) {

    public enum Type { AUTORISEE, REFUSEE, ANNULEE, REMBOURSEMENT }

    /** Décision sur le paiement ; null si le porteur n'a rien à apprendre (attente d'un code, capture). */
    public static PaymentEvent ofDecision(TransactionJournalEntry entry) {
        Type type = switch (entry.getStatus()) {
            case AUTORISEE -> Type.AUTORISEE;
            case REFUSEE -> Type.REFUSEE;
            case ANNULEE -> Type.ANNULEE;
            case EN_ATTENTE, CAPTUREE, REMBOURSEE -> null;
        };
        if (type == null) {
            return null;
        }
        return new PaymentEvent(entry.getTransactionId() + ":" + type, type, entry.getTransactionId(),
                entry.getDeclineCode(), entry.getAmount(), entry.getCurrency(), entry.getRespondedAt());
    }

    /** Un remboursement, même partiel : le statut de la transaction peut rester CAPTUREE. */
    public static PaymentEvent ofRefund(UUID transactionId, UUID refundId, long amount, String currency, Instant at) {
        return new PaymentEvent(refundId + ":" + Type.REMBOURSEMENT, Type.REMBOURSEMENT, transactionId,
                null, amount, currency, at);
    }
}
