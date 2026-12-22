package com.cartati.switching.admin;

import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicReference;

/**
 * CFL-43 : stocke le mode de panne actif (null = aucun).
 * Thread-safe via AtomicReference — lecture sans verrou dans le chemin critique d'autorisation.
 */
@Component
public class FaultModeHolder {

    private final AtomicReference<FaultMode> active = new AtomicReference<>(null);

    public FaultMode get() {
        return active.get();
    }

    public void set(FaultMode mode) {
        active.set(mode);
    }

    public void clear() {
        active.set(null);
    }
}
