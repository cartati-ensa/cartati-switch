package com.cartati.switching.admin;

import com.cartati.switching.settlement.SettlementJob;
import com.cartati.switching.settlement.SettlementResult;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/**
 * CFL-61 : lance la compensation à la main (démo, ou reprise après une panne de Kafka).
 * Route interne : la Gateway ne l'expose pas, et elle ne doit pas l'exposer sans authentification.
 */
@RestController
@RequestMapping("/api/v1/admin/settlements")
public class SettlementAdminController {

    private final SettlementJob settlementJob;

    public SettlementAdminController(SettlementJob settlementJob) {
        this.settlementJob = settlementJob;
    }

    /** Sans date : la veille. 503 si au moins un fichier n'a pas pu être envoyé. */
    @PostMapping
    public ResponseEntity<List<SettlementResult>> run(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date
    ) {
        List<SettlementResult> results = settlementJob.run(date != null ? date : settlementJob.yesterday());
        boolean allSent = results.stream().allMatch(SettlementResult::sent);
        return ResponseEntity.status(allSent ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE).body(results);
    }
}
