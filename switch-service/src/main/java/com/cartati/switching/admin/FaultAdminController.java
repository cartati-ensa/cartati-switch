package com.cartati.switching.admin;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * CFL-43 : endpoint admin « mode panne » pour l'encadrant.
 *
 * <pre>
 *   GET    /api/v1/admin/failure-mode                     → mode actif, null si aucun
 *   PUT    /api/v1/admin/failure-mode?mode=BANQUE_LENTE   → active le mode
 *   DELETE /api/v1/admin/failure-mode                     → désactive (retour nominal)
 * </pre>
 *
 * Protégé par X-User-Role injecté par la Gateway (JWT vérifié côté Gateway, en-têtes d'identité
 * client supprimés). Absent → 401 ; différent de ADMIN → 403.
 */
@RestController
@RequestMapping("/api/v1/admin/failure-mode")
public class FaultAdminController {

    static final String USER_ROLE_HEADER = "X-User-Role";
    private static final String ROLE_ADMIN = "ADMIN";

    private final FaultModeHolder faultModeHolder;

    public FaultAdminController(FaultModeHolder faultModeHolder) {
        this.faultModeHolder = faultModeHolder;
    }

    /** Mode actif ; {@code null} quand tout fonctionne. */
    public record FaultState(FaultMode mode) {
    }

    @GetMapping
    public FaultState current(@RequestHeader(value = USER_ROLE_HEADER, required = false) String role) {
        requireAdmin(role);
        return new FaultState(faultModeHolder.get());
    }

    @PutMapping
    public ResponseEntity<String> activate(
            @RequestHeader(value = USER_ROLE_HEADER, required = false) String role,
            @RequestParam FaultMode mode) {
        requireAdmin(role);
        faultModeHolder.set(mode);
        return ResponseEntity.ok("Mode panne activé : " + mode);
    }

    @DeleteMapping
    public ResponseEntity<String> deactivate(
            @RequestHeader(value = USER_ROLE_HEADER, required = false) String role) {
        requireAdmin(role);
        faultModeHolder.clear();
        return ResponseEntity.ok("Mode panne désactivé");
    }

    private static void requireAdmin(String role) {
        if (role == null) {
            throw new MissingIdentityException();
        }
        if (!ROLE_ADMIN.equals(role)) {
            throw new AdminAccessDeniedException();
        }
    }
}
