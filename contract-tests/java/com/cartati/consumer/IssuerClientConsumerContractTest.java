package com.cartati.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.cartati.switching.config.IssuerClientConfig;
import com.cartati.switching.routing.IssuerAuthorizationRequest;
import com.cartati.switching.routing.IssuerAuthorizationResponse;
import com.cartati.switching.routing.IssuerClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.contract.stubrunner.spring.AutoConfigureStubRunner;
import org.springframework.cloud.contract.stubrunner.spring.StubRunnerProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpClientErrorException;

/**
 * Tests de contrat CONSOMMATEUR B -> C (CFL-25, lot 3B).
 *
 * <p>On exerce le <em>vrai</em> {@link IssuerClient} de production, construit avec le
 * {@code RestClient.Builder} {@code @LoadBalanced} réel de {@link IssuerClientConfig}. Les requêtes
 * {@code http://issuer-service/...} sont résolues par Spring Cloud LoadBalancer vers le port dynamique
 * d'un serveur WireMock démarré par Spring Cloud Contract <b>Stub Runner</b> (mode LOCAL) et alimenté
 * par les stubs <b>réellement générés par l'émetteur C</b>
 * ({@code com.cartati:issuer-service:0.1.0-SNAPSHOT:stubs}). On ne mocke ni {@link IssuerClient} ni
 * {@code RestClient} ; on n'écrit aucun mapping WireMock à la main ; on ne démarre ni l'issuer réel,
 * ni Eureka, ni PostgreSQL.
 *
 * <p>Ce qui est vérifié ici est le <b>contrat HTTP</b> (forme de la requête émise et interprétation de
 * la réponse). La découverte de services Eureka de production est hors périmètre : elle est remplacée
 * par la résolution « stubbée » de Stub Runner (serviceId = artifactId = {@code issuer-service}).
 *
 * <p><b>Isolation du contexte.</b> La config {@link ConsumerContractTestConfig} est une
 * {@code @Configuration} <em>primaire</em> passée via {@code classes} : cela empêche
 * {@code @SpringBootTest} de rechercher {@code SwitchServiceApplication}, qui n'est donc pas chargée
 * (ni JPA, ni PostgreSQL, ni les contrôleurs). Ce test vit dans le package {@code com.cartati.consumer},
 * hors du package de balayage de l'application ({@code com.cartati.switching}) : la config ne peut donc
 * pas être détectée accidentellement par les autres tests Spring du module.
 *
 * <p>Les données utilisées sont <b>exclusivement fictives</b> (PAN fictif de BIN 400000, CVV fictif).
 * Stub Runner / WireMock peut journaliser les corps de requêtes en mode verbeux pendant les tests ;
 * aucune donnée réelle n'est donc exposée, mais on ne garantit pas que le corps ne soit jamais
 * journalisé.
 */
@SpringBootTest(
        classes = IssuerClientConsumerContractTest.ConsumerContractTestConfig.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "eureka.client.enabled=false",
                "spring.cloud.service-registry.auto-registration.enabled=false"
        })
@AutoConfigureStubRunner(
        ids = "com.cartati:issuer-service:0.1.0-SNAPSHOT:stubs",
        stubsMode = StubRunnerProperties.StubsMode.LOCAL)
class IssuerClientConsumerContractTest {

    // Nom logique du service émetteur, tel que résolu via @LoadBalanced en production.
    private static final String ISSUER_SERVICE = "issuer-service";

    // Valeurs EXACTES attendues par les mappings fournisseurs de C (données fictives).
    private static final String PAN = "4000001234567890";
    private static final String CVV = "123";
    private static final int EXPIRY_MONTH = 9;
    private static final int EXPIRY_YEAR = 2028;
    private static final String CURRENCY = "MAD";
    private static final String CHANNEL = "ECOMMERCE";
    private static final String MERCHANT_ID = "M-0001";
    private static final String MERCHANT_COUNTRY = "MA";
    private static final Instant REQUESTED_AT = Instant.parse("2026-12-14T10:15:30Z");
    private static final Instant RESPONDED_AT = Instant.parse("2026-12-14T10:15:31Z");
    private static final String MASKED_PAN = "400000******7890";

    // CFL-48 : le scénario "accepté immédiat" du fournisseur C est désormais en POS (ECOMMERCE -> OTP).
    private static final UUID APPROVED_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID DECLINED_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID INVALID_AMOUNT_ID = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final UUID OTP_PENDING_ID = UUID.fromString("aaaa0001-0000-0000-0000-000000000001");
    private static final UUID OTP_VALID_ID = UUID.fromString("aaaa0002-0000-0000-0000-000000000002");
    private static final UUID OTP_STATE_EXPIRED_ID = UUID.fromString("aaaa0006-0000-0000-0000-000000000006");

    @Autowired
    private IssuerClient issuerClient;

    private static IssuerAuthorizationRequest requestFor(UUID transactionId, long amountCents) {
        return requestFor(transactionId, amountCents, CHANNEL);
    }

    private static IssuerAuthorizationRequest requestFor(UUID transactionId, long amountCents, String channel) {
        return new IssuerAuthorizationRequest(
                transactionId, PAN, EXPIRY_MONTH, EXPIRY_YEAR, amountCents, CURRENCY, channel,
                MERCHANT_ID, REQUESTED_AT, CVV, MERCHANT_COUNTRY);
    }

    /** Scénario 1 : autorisation acceptée immédiatement (POS, HTTP 200, AUTORISEE). */
    @Test
    void autorisation_acceptee_est_correctement_deserialisee() {
        IssuerAuthorizationResponse response =
                issuerClient.authorize(ISSUER_SERVICE, requestFor(APPROVED_ID, 12550L, "POS"));

        assertThat(response).isNotNull();
        assertThat(response.transactionId()).isEqualTo(APPROVED_ID);
        assertThat(response.status()).isEqualTo("AUTORISEE");
        assertThat(response.authorizationCode()).isEqualTo("A1B2C3");
        assertThat(response.authorizedAmountCents()).isEqualTo(12550L);
        assertThat(response.maskedPan()).isEqualTo(MASKED_PAN);
        // Désérialisation de la date ISO-8601 UTC en Instant.
        assertThat(response.respondedAt()).isEqualTo(RESPONDED_AT);
        // Invariants métier : une autorisation acceptée ne porte pas de code de refus.
        assertThat(response.declineCode()).isNull();
        assertThat(response.otpRequired()).isFalse();
        assertThat(response.otpExpiresAt()).isNull();
    }

    /** CFL-48 — Scénario OTP 1 : paiement ECOMMERCE -> 200 EN_ATTENTE, otpRequired=true, otpExpiresAt. */
    @Test
    void attente_otp_est_correctement_deserialisee() {
        IssuerAuthorizationResponse response =
                issuerClient.authorize(ISSUER_SERVICE, requestFor(OTP_PENDING_ID, 12550L, "ECOMMERCE"));

        assertThat(response).isNotNull();
        assertThat(response.transactionId()).isEqualTo(OTP_PENDING_ID);
        assertThat(response.status()).isEqualTo("EN_ATTENTE");
        assertThat(response.otpRequired()).isTrue();
        assertThat(response.otpExpiresAt()).isNotNull();
        assertThat(response.authorizationCode()).isNull();
        assertThat(response.declineCode()).isNull();
        assertThat(response.maskedPan()).isEqualTo(MASKED_PAN);
    }

    /** CFL-48 — Scénario OTP 2 : soumission d'un OTP correct via le vrai IssuerClient.submitOtp -> AUTORISEE. */
    @Test
    void soumission_otp_correct_est_correctement_deserialisee() {
        IssuerAuthorizationResponse response =
                issuerClient.submitOtp(ISSUER_SERVICE, OTP_VALID_ID, "482913");

        assertThat(response).isNotNull();
        assertThat(response.transactionId()).isEqualTo(OTP_VALID_ID);
        assertThat(response.status()).isEqualTo("AUTORISEE");
        assertThat(response.authorizationCode()).isEqualTo("A1B2C3");
        assertThat(response.otpRequired()).isFalse();
        assertThat(response.declineCode()).isNull();
    }

    /** CFL-48 — Scénario OTP 3 : lecture d'état (GET) d'un OTP expiré sans soumission -> REFUSEE + OTP_INVALIDE. */
    @Test
    void lecture_etat_otp_expire_est_correctement_deserialisee() {
        IssuerAuthorizationResponse response =
                issuerClient.getState(ISSUER_SERVICE, OTP_STATE_EXPIRED_ID);

        assertThat(response).isNotNull();
        assertThat(response.transactionId()).isEqualTo(OTP_STATE_EXPIRED_ID);
        assertThat(response.status()).isEqualTo("REFUSEE");
        assertThat(response.declineCode()).isEqualTo("OTP_INVALIDE");
        assertThat(response.otpRequired()).isFalse();
        assertThat(response.authorizationCode()).isNull();
    }

    /** Scénario 2 : refus métier (HTTP 200, REFUSEE + declineCode), pas une erreur HTTP. */
    @Test
    void refus_metier_est_une_reponse_200_pas_une_exception_http() {
        IssuerAuthorizationResponse response =
                issuerClient.authorize(ISSUER_SERVICE, requestFor(DECLINED_ID, 12550L));

        assertThat(response).isNotNull();
        assertThat(response.transactionId()).isEqualTo(DECLINED_ID);
        assertThat(response.status()).isEqualTo("REFUSEE");
        assertThat(response.declineCode()).isEqualTo("SOLDE_INSUFFISANT");
        // Un refus ne porte pas de code d'autorisation.
        assertThat(response.authorizationCode()).isNull();
        // Champs OTP attendus pour un refus métier direct.
        assertThat(response.otpRequired()).isFalse();
        assertThat(response.otpExpiresAt()).isNull();
        assertThat(response.maskedPan()).isEqualTo(MASKED_PAN);
        assertThat(response.respondedAt()).isEqualTo(RESPONDED_AT);
    }

    /**
     * Scénario 3 : montant invalide (amountCents = 0) -> HTTP 400 application/problem+json.
     *
     * <p>On vérifie le comportement réel du {@code RestClient} : {@code .retrieve().body(...)} lève une
     * {@link HttpClientErrorException} sur 4xx. L'assertion sur le statut est <b>stricte</b> (exactement
     * 400) : un 404 (requête non appariée à un stub) ferait donc échouer ce test et ne peut pas être
     * confondu avec un succès.
     */
    @Test
    void montant_invalide_produit_une_erreur_http_400_problem_json() throws Exception {
        HttpClientErrorException error = assertThrows(
                HttpClientErrorException.class,
                () -> issuerClient.authorize(ISSUER_SERVICE, requestFor(INVALID_AMOUNT_ID, 0L)));

        // Statut : strictement 400 (un 404 de stub non reconnu échouerait ici).
        assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // Content-Type compatible application/problem+json.
        assertThat(error.getResponseHeaders()).isNotNull();
        assertThat(error.getResponseHeaders().getContentType())
                .isNotNull()
                .matches(contentType -> contentType.isCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON),
                        "Content-Type compatible avec application/problem+json");

        // Corps analysé en JSON structuré (pas de simple recherche de chaîne).
        JsonNode body = new ObjectMapper().readTree(error.getResponseBodyAsString());
        assertThat(body.path("code").asText()).isEqualTo("VALIDATION_ERROR");
        // detail doit etre une vraie chaine non vide : on refuse un null/non-textuel masque par asText().
        assertThat(body.path("detail").isTextual()).isTrue();
        assertThat(body.path("detail").textValue()).isNotBlank();
    }

    /**
     * Contexte minimal et isolé : seuls {@link IssuerClientConfig} (builder {@code @LoadBalanced}) et
     * {@link IssuerClient} sont chargés. {@code @EnableAutoConfiguration} active Spring Cloud
     * LoadBalancer et l'intégration cloud de Stub Runner ; DataSource/JPA sont exclues ; Eureka est
     * désactivé par propriété. En tant que {@code @Configuration} primaire fournie via {@code classes},
     * elle empêche le chargement de {@code SwitchServiceApplication}.
     */
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = {
            DataSourceAutoConfiguration.class,
            DataSourceTransactionManagerAutoConfiguration.class,
            HibernateJpaAutoConfiguration.class,
            JpaRepositoriesAutoConfiguration.class
    })
    @Import({IssuerClientConfig.class, IssuerClient.class})
    static class ConsumerContractTestConfig {
    }
}
