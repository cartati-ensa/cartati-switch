package com.cartati.switching.routing;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

//Configuration de la table de routage BIN vers les services émetteurs.
@Component
@ConfigurationProperties(prefix = "cartati.switch.routing")
public class BinRoutingProperties {

    private Map<String, String> binToIssuer = new HashMap<>();

    public Map<String, String> getBinToIssuer() {
        return binToIssuer;
    }

    public void setBinToIssuer(Map<String, String> binToIssuer) {
        this.binToIssuer = binToIssuer;
    }
}
