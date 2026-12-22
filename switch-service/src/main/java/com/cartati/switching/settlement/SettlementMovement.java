package com.cartati.switching.settlement;

import com.cartati.switching.journal.TransactionStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * CFL-61 : un mouvement d'argent accepté par l'émetteur (une capture ou un remboursement).
 * Une ligne ici = une future ligne « D » du fichier de compensation. Jamais modifiée après création.
 */
@Entity
@Table(name = "settlement_movement")
public class SettlementMovement {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Identifie l'opération : une demande renvoyée deux fois ne crée qu'un seul mouvement. */
    @Column(name = "operation_key", nullable = false, unique = true, updatable = false, length = 50)
    private String operationKey;

    @Column(name = "transaction_id", nullable = false, updatable = false)
    private UUID transactionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "movement_type", nullable = false, updatable = false, length = 10)
    private MovementType movementType;

    /** Renseigné seulement pour un remboursement. */
    @Column(name = "refund_id", updatable = false)
    private UUID refundId;

    /** Montant du mouvement, en centimes. */
    @Column(nullable = false, updatable = false)
    private long amount;

    /** Statut de la transaction juste après ce mouvement. */
    @Enumerated(EnumType.STRING)
    @Column(name = "transaction_status", nullable = false, updatable = false, length = 20)
    private TransactionStatus transactionStatus;

    /** Date donnée par l'émetteur : c'est elle qui décide de la journée de compensation. */
    @Column(name = "movement_at", nullable = false, updatable = false)
    private Instant movementAt;

    protected SettlementMovement() {
    }

    /** Une transaction n'est capturée qu'une fois : le transactionId suffit comme clé. */
    public static SettlementMovement capture(
            UUID transactionId, long amount, TransactionStatus transactionStatus, Instant movementAt) {
        return create("CAPTURE:" + transactionId, transactionId, MovementType.CAPTURE, null,
                amount, transactionStatus, movementAt);
    }

    /** Une transaction peut avoir plusieurs remboursements : la clé est le refundId généré par A. */
    public static SettlementMovement refund(
            UUID transactionId, UUID refundId, long amount, TransactionStatus transactionStatus, Instant movementAt) {
        if (refundId == null) {
            throw new IllegalArgumentException("refundId obligatoire");
        }
        return create("REFUND:" + refundId, transactionId, MovementType.REFUND, refundId,
                amount, transactionStatus, movementAt);
    }

    private static SettlementMovement create(
            String operationKey, UUID transactionId, MovementType movementType, UUID refundId,
            long amount, TransactionStatus transactionStatus, Instant movementAt) {
        if (amount <= 0) {
            throw new IllegalArgumentException("Le montant doit être positif (en centimes)");
        }
        SettlementMovement movement = new SettlementMovement();
        movement.operationKey = operationKey;
        movement.transactionId = transactionId;
        movement.movementType = movementType;
        movement.refundId = refundId;
        movement.amount = amount;
        movement.transactionStatus = transactionStatus;
        movement.movementAt = movementAt;
        return movement;
    }

    public Long getId() { return id; }
    public String getOperationKey() { return operationKey; }
    public UUID getTransactionId() { return transactionId; }
    public MovementType getMovementType() { return movementType; }
    public UUID getRefundId() { return refundId; }
    public long getAmount() { return amount; }
    public TransactionStatus getTransactionStatus() { return transactionStatus; }
    public Instant getMovementAt() { return movementAt; }
}
