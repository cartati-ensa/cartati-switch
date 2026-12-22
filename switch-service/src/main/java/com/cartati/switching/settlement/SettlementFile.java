package com.cartati.switching.settlement;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/** CFL-61 : fichier généré, conservé pour pouvoir le renvoyer à l'identique (même fileId). */
@Entity
@Table(name = "settlement_file",
        uniqueConstraints = @UniqueConstraint(columnNames = {"issuer_id", "settlement_date", "sequence_number"}))
public class SettlementFile {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "file_id", nullable = false, unique = true, updatable = false)
    private UUID fileId;

    @Column(name = "issuer_id", nullable = false, updatable = false, length = 100)
    private String issuerId;

    @Column(name = "settlement_date", nullable = false, updatable = false)
    private LocalDate settlementDate;

    @Column(name = "sequence_number", nullable = false, updatable = false)
    private int sequenceNumber;

    @Column(nullable = false, updatable = false, columnDefinition = "text")
    private String content;

    @Column(name = "generated_at", nullable = false, updatable = false)
    private Instant generatedAt;

    /** Vide tant que Kafka n'a pas confirmé la réception. */
    @Column(name = "sent_at")
    private Instant sentAt;

    protected SettlementFile() {
    }

    public SettlementFile(UUID fileId, String issuerId, LocalDate settlementDate, int sequenceNumber,
                          String content, Instant generatedAt) {
        this.fileId = fileId;
        this.issuerId = issuerId;
        this.settlementDate = settlementDate;
        this.sequenceNumber = sequenceNumber;
        this.content = content;
        this.generatedAt = generatedAt;
    }

    public String fileName() {
        return "CARTATI_SETTLEMENT_%s_%s_%03d.csv".formatted(
                issuerId, settlementDate.format(DateTimeFormatter.BASIC_ISO_DATE), sequenceNumber);
    }

    /** Le fichier sans sa ligne H, seule ligne qui change à chaque génération. */
    String body() {
        return content.substring(content.indexOf('\n') + 1);
    }

    void markSent(Instant when) {
        this.sentAt = when;
    }

    public Long getId() { return id; }
    public UUID getFileId() { return fileId; }
    public String getIssuerId() { return issuerId; }
    public LocalDate getSettlementDate() { return settlementDate; }
    public int getSequenceNumber() { return sequenceNumber; }
    public String getContent() { return content; }
    public Instant getGeneratedAt() { return generatedAt; }
    public Instant getSentAt() { return sentAt; }
}
