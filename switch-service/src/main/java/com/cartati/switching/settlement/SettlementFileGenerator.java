package com.cartati.switching.settlement;

import com.cartati.switching.journal.TransactionJournalEntry;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

/** CFL-61 : écrit le CSV décrit dans contracts/settlement-file-format.md (lignes H, D puis T). */
@Component
public class SettlementFileGenerator {

    static final String FORMAT_VERSION = "1.0";

    public String generate(String issuerId, LocalDate settlementDate, Instant generatedAt, UUID fileId,
                           List<SettlementDetail> details) {
        return line("H", FORMAT_VERSION, issuerId, settlementDate, seconds(generatedAt), fileId)
                + generateBody(details);
    }

    /** Lignes D et T seules : elles ne changent que si les mouvements changent. */
    String generateBody(List<SettlementDetail> details) {
        StringBuilder body = new StringBuilder();
        int lineNumber = 0;
        int captureCount = 0;
        long captureTotal = 0;
        int refundCount = 0;
        long refundTotal = 0;

        for (SettlementDetail detail : details) {
            SettlementMovement movement = detail.movement();
            TransactionJournalEntry transaction = detail.transaction();
            // Réponse d'autorisation perdue : la date de réception de la demande est la plus proche connue.
            Instant authorizedAt = transaction.getAuthorizedAt() != null
                    ? transaction.getAuthorizedAt() : transaction.getReceivedAt();
            lineNumber++;
            body.append(line("D", lineNumber, movement.getMovementType(), movement.getTransactionId(),
                    movement.getRefundId(), transaction.getAuthorizationCode(), transaction.getBin(),
                    transaction.getMaskedPan(), transaction.getMerchantId(), transaction.getTerminalId(),
                    movement.getAmount(), transaction.getCurrency(), movement.getTransactionStatus(),
                    seconds(authorizedAt), seconds(movement.getMovementAt())));

            if (movement.getMovementType() == MovementType.CAPTURE) {
                captureCount++;
                captureTotal = Math.addExact(captureTotal, movement.getAmount());
            } else {
                refundCount++;
                refundTotal = Math.addExact(refundTotal, movement.getAmount());
            }
        }
        return body.append(line("T", lineNumber, captureCount, captureTotal, refundCount, refundTotal,
                captureTotal - refundTotal)).toString();
    }

    private static Instant seconds(Instant instant) {
        return instant.truncatedTo(ChronoUnit.SECONDS);
    }

    private static String line(Object... fields) {
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < fields.length; i++) {
            if (i > 0) {
                line.append(';');
            }
            line.append(clean(fields[i]));
        }
        return line.append('\n').toString();
    }

    /** merchantId et terminalId viennent de A : un « ; » ou un retour à la ligne casserait tout le fichier. */
    private static String clean(Object field) {
        return field == null ? "" : field.toString().replaceAll("[;\\r\\n]", "_");
    }
}
