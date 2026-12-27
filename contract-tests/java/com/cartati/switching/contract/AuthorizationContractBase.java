package com.cartati.switching.contract;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import com.cartati.switching.admin.FaultModeHolder;
import com.cartati.switching.controller.AuthorizationController;
import com.cartati.switching.fraud.FraudDetectionService;
import com.cartati.switching.fraud.FraudProperties;
import com.cartati.switching.journal.JournalDecision;
import com.cartati.switching.journal.TransactionJournalEntry;
import com.cartati.switching.journal.TransactionJournalRepository;
import com.cartati.switching.journal.TransactionJournalService;
import com.cartati.switching.journal.TransactionJournalService.IdempotentJournalResult;
import com.cartati.switching.journal.TransactionStatus;
import com.cartati.switching.resilience.IssuerCircuitBreaker;
import com.cartati.switching.routing.AuthorizationRoutingService;
import com.cartati.switching.routing.BinRoutingProperties;
import com.cartati.switching.routing.BinRoutingService;
import com.cartati.switching.routing.IssuerAuthorizationRequest;
import com.cartati.switching.routing.IssuerAuthorizationResponse;
import com.cartati.switching.routing.IssuerClient;
import com.cartati.switching.routing.IssuerOperationResponse;
import com.cartati.switching.metrics.PaymentMetrics;
import com.cartati.switching.routing.TokenClient;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import java.time.Duration;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.PathNotFoundException;
import io.restassured.module.mockmvc.RestAssuredMockMvc;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.InOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcBuilderCustomizer;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultMatcher;

/**
 * Base des tests de contrat fournisseur (A -> B) générés par Spring Cloud Contract pour le switch.
 *
 * <p>On garde le vrai {@link AuthorizationController}, le vrai {@link AuthorizationRoutingService}
 * et le vrai {@link BinRoutingService} (routage BIN réel, configuré de façon déterministe via
 * {@link TestPropertySource}). Seuls les collaborateurs externes sont mockés : {@link IssuerClient}
 * (appel réseau vers l'émetteur C) et {@link TransactionJournalService} (persistance JPA).
 *
 * <p>Les stubs du {@link IssuerClient} sont volontairement restrictifs : le mock ne répond que si la
 * requête B -> C reçue conserve le {@code transactionId}, reporte {@code amount} vers
 * {@code amountCents} à l'identique, garde la devise MAD, le canal, l'horodatage et mappe
 * correctement les objets {@code card} et {@code merchant}. Toute déviation ne correspond à aucun
 * stub, l'émetteur renvoie {@code null} et le contrat échoue. C'est ainsi que la conservation des
 * montants/centimes, du transactionId, de requestedAt et le mapping card/merchant sont réellement
 * vérifiés côté requête, sans mock permissif. Données exclusivement fictives (PAN fictif Luhn-valide,
 * BIN 400000).
 *
 * <p>{@code print = NONE} évite que MockMvc n'affiche le corps de requête (PAN/CVV, même fictifs)
 * en cas d'échec ; cela ne constitue pas une garantie générale d'absence de fuite. Les gardes
 * transverses sur les réponses (clés sensibles, invariants métier, ordre et valeurs de
 * journalisation) sont portées par {@link ContractResponseGuards}.
 */
@WebMvcTest(AuthorizationController.class)
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@EnableConfigurationProperties(BinRoutingProperties.class)
@Import({
        AuthorizationRoutingService.class,
        BinRoutingService.class,
        AuthorizationContractBase.TimeLimiterTestConfig.class,
        AuthorizationContractBase.ContractResponseGuards.class,
        FaultModeHolder.class,
        FraudDetectionService.class,
        FraudProperties.class
})
@TestPropertySource(properties = "cartati.switch.routing.bin-to-issuer.400000=issuer-service")
public abstract class AuthorizationContractBase {

    // UUID v4 fictifs et déterministes, conformes au format du contrat OpenAPI A -> B.
    private static final UUID APPROVED_ID = UUID.fromString("3f6c1a52-8e4b-4d1f-9a7e-2b5c6d7e8f90");
    private static final UUID DECLINED_ID = UUID.fromString("5c2e9b74-1a3d-4f6b-8e2c-9d7a4b1f0c3e");
    private static final UUID OTP_ID = UUID.fromString("7a1d9c3e-0b2f-4e6a-8d5c-1f2e3a4b5c6d");
    // CFL-70 : capture d'une transaction déjà autorisée (déjà présente dans le journal).
    private static final UUID CAPTURED_ID = UUID.fromString("9b8e7d6c-5a4b-4c3d-8e2f-1a0b9c8d7e6f");

    // CFL-48 / CFL-69 : OTP, annulation et remboursement d'une transaction déjà présente dans le journal.
    private static final UUID OTP_VALID_ID = UUID.fromString("2f6d8b1a-4c3e-4a5b-9d7f-6e8c0a1b2c3d");
    private static final UUID CANCELLED_ID = UUID.fromString("4b7e9c2d-5f1a-4d6c-8b3e-0a9d8c7b6e5f");
    private static final UUID REFUNDED_ID = UUID.fromString("6d9f1b3c-7a2e-4f8d-9c5b-1e0f2a3b4c5d");
    private static final UUID REFUND_ID = UUID.fromString("8e1a3c5d-9b4f-4a7e-8d6c-3f2b1a0c9d8e");
    private static final long REFUND_AMOUNT = 5000L;
    // BIN 999999 : aucun émetteur configuré.
    private static final UUID UNKNOWN_BIN_ID = UUID.fromString("1c4a6e8b-3d5f-4b7a-9e2c-5f7d9b0a1c2e");

    private static final String ISSUER_SERVICE = "issuer-service";
    // PAN fictif Luhn-valide, BIN 400000.
    private static final String PAN = "4000001234567899";
    private static final long AMOUNT = 12550L;
    private static final String CURRENCY = "MAD";
    private static final String CHANNEL = "ECOMMERCE";
    private static final String MERCHANT_ID = "M-0001";
    private static final String MERCHANT_COUNTRY = "MA";
    private static final String CVV = "123";
    private static final int EXPIRY_MONTH = 9;
    private static final int EXPIRY_YEAR = 2028;
    private static final String MASKED_PAN = "400000******7899";
    private static final String AUTHORIZATION_CODE = "A1B2C3";
    private static final String DECLINE_CODE = "SOLDE_INSUFFISANT";
    private static final Instant REQUESTED_AT = Instant.parse("2026-12-14T10:15:30Z");
    private static final Instant RESPONDED_AT = Instant.parse("2026-12-14T10:15:31Z");
    private static final Instant OTP_EXPIRES_AT = Instant.parse("2026-12-14T10:20:31Z");

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private IssuerClient issuerClient;

    @MockBean
    private TransactionJournalService journalService;

    /** CFL-45 : jamais appelé, les contrats actuels sont des paiements par carte. */
    @MockBean
    private TokenClient tokenClient;

    /** CFL-44 : anti-fraude réel ; le mock répond 0 paiement récent, la règle de fréquence reste muette. */
    @MockBean
    private TransactionJournalRepository journalRepository;

    @BeforeEach
    void setUp() {
        RestAssuredMockMvc.mockMvc(mockMvc);

        IssuerAuthorizationResponse approved = new IssuerAuthorizationResponse(
                APPROVED_ID, "AUTORISEE", null, AUTHORIZATION_CODE, false, null, AMOUNT, MASKED_PAN,
                null, RESPONDED_AT);
        IssuerAuthorizationResponse declined = new IssuerAuthorizationResponse(
                DECLINED_ID, "REFUSEE", DECLINE_CODE, null, false, null, null, MASKED_PAN,
                "Solde insuffisant", RESPONDED_AT);
        IssuerAuthorizationResponse otpPending = new IssuerAuthorizationResponse(
                OTP_ID, "EN_ATTENTE", null, null, true, OTP_EXPIRES_AT, null, MASKED_PAN, null,
                RESPONDED_AT);

        when(issuerClient.authorize(eq(ISSUER_SERVICE), argThat(request -> routedAs(request, APPROVED_ID))))
                .thenReturn(approved);
        when(issuerClient.authorize(eq(ISSUER_SERVICE), argThat(request -> routedAs(request, DECLINED_ID))))
                .thenReturn(declined);
        when(issuerClient.authorize(eq(ISSUER_SERVICE), argThat(request -> routedAs(request, OTP_ID))))
                .thenReturn(otpPending);

        // CFL-40 : findOrRecordRequest remplace recordRequest dans le chemin nominal de authorize().
        // On stub une nouvelle entrée EN_ATTENTE (alreadyExists=false) pour chaque transactionId.
        TransactionJournalEntry approvedEntry = mock(TransactionJournalEntry.class);
        when(approvedEntry.getTransactionId()).thenReturn(APPROVED_ID);
        TransactionJournalEntry declinedEntry = mock(TransactionJournalEntry.class);
        when(declinedEntry.getTransactionId()).thenReturn(DECLINED_ID);
        TransactionJournalEntry otpEntry = mock(TransactionJournalEntry.class);
        when(otpEntry.getTransactionId()).thenReturn(OTP_ID);

        when(journalService.findOrRecordRequest(
                argThat(r -> r != null && APPROVED_ID.equals(r.transactionId())), eq(ISSUER_SERVICE)))
                .thenReturn(new IdempotentJournalResult(approvedEntry, false));
        when(journalService.findOrRecordRequest(
                argThat(r -> r != null && DECLINED_ID.equals(r.transactionId())), eq(ISSUER_SERVICE)))
                .thenReturn(new IdempotentJournalResult(declinedEntry, false));
        when(journalService.findOrRecordRequest(
                argThat(r -> r != null && OTP_ID.equals(r.transactionId())), eq(ISSUER_SERVICE)))
                .thenReturn(new IdempotentJournalResult(otpEntry, false));

        // CFL-48 : recordResponse renvoie désormais la décision réellement persistée (garde-fou
        // anti-rétrogradation) ; relay() bâtit la réponse A à partir de cet instantané. Le mock
        // reflète ce retour, sinon decision.status() lève une NPE. Les valeurs correspondent à
        // l'état conservé attendu ; les arguments transmis restent vérifiés par ContractResponseGuards.
        when(journalService.recordResponse(
                eq(APPROVED_ID), eq(TransactionStatus.AUTORISEE), isNull(), eq(AUTHORIZATION_CODE), eq(RESPONDED_AT)))
                .thenReturn(new JournalDecision(
                        TransactionStatus.AUTORISEE, null, AUTHORIZATION_CODE, MASKED_PAN, AMOUNT, CURRENCY, RESPONDED_AT));
        when(journalService.recordResponse(
                eq(DECLINED_ID), eq(TransactionStatus.REFUSEE), eq(DECLINE_CODE), isNull(), eq(RESPONDED_AT)))
                .thenReturn(new JournalDecision(
                        TransactionStatus.REFUSEE, DECLINE_CODE, null, MASKED_PAN, AMOUNT, CURRENCY, RESPONDED_AT));
        when(journalService.recordResponse(
                eq(OTP_ID), eq(TransactionStatus.EN_ATTENTE), isNull(), isNull(), eq(RESPONDED_AT), eq(OTP_EXPIRES_AT)))
                .thenReturn(new JournalDecision(
                        TransactionStatus.EN_ATTENTE, null, null, MASKED_PAN, AMOUNT, CURRENCY, RESPONDED_AT));

        // CFL-70 : capture. La transaction autorisée est lue dans le journal (émetteur, PAN masqué,
        // montant, devise), la capture est relayée à l'émetteur avec le montant exact, puis la réponse
        // CAPTUREE est journalisée. Le mock émetteur ne répond qu'aux arguments exacts.
        TransactionJournalEntry authorized = mock(TransactionJournalEntry.class);
        when(authorized.getIssuerService()).thenReturn(ISSUER_SERVICE);
        when(authorized.getMaskedPan()).thenReturn(MASKED_PAN);
        when(authorized.getAmount()).thenReturn(AMOUNT);
        when(authorized.getCurrency()).thenReturn(CURRENCY);
        when(journalService.findByTransactionId(CAPTURED_ID)).thenReturn(Optional.of(authorized));
        when(issuerClient.capture(ISSUER_SERVICE, CAPTURED_ID, AMOUNT)).thenReturn(new IssuerOperationResponse(
                CAPTURED_ID, null, "SUCCESS", null, "CAPTUREE", AMOUNT, null, null, RESPONDED_AT));

        // CFL-48 : OTP correct relayé à l'émetteur.
        when(journalService.findByTransactionId(OTP_VALID_ID)).thenReturn(Optional.of(authorized));
        when(issuerClient.submitOtp(ISSUER_SERVICE, OTP_VALID_ID, "482913")).thenReturn(
                new IssuerAuthorizationResponse(OTP_VALID_ID, "AUTORISEE", null, AUTHORIZATION_CODE, false, null,
                        AMOUNT, MASKED_PAN, null, RESPONDED_AT));
        when(journalService.recordResponse(
                eq(OTP_VALID_ID), eq(TransactionStatus.AUTORISEE), isNull(), eq(AUTHORIZATION_CODE), eq(RESPONDED_AT)))
                .thenReturn(new JournalDecision(
                        TransactionStatus.AUTORISEE, null, AUTHORIZATION_CODE, MASKED_PAN, AMOUNT, CURRENCY, RESPONDED_AT));

        // CFL-69 : annulation (motif traduit en CANCELLATION) et remboursement partiel.
        when(journalService.findByTransactionId(CANCELLED_ID)).thenReturn(Optional.of(authorized));
        when(issuerClient.reverse(ISSUER_SERVICE, CANCELLED_ID, "CANCELLATION")).thenReturn(
                new IssuerOperationResponse(
                        CANCELLED_ID, null, "SUCCESS", null, "ANNULEE", null, null, null, RESPONDED_AT));
        when(journalService.findByTransactionId(REFUNDED_ID)).thenReturn(Optional.of(authorized));
        when(issuerClient.refund(ISSUER_SERVICE, REFUNDED_ID, REFUND_ID, REFUND_AMOUNT)).thenReturn(
                new IssuerOperationResponse(REFUNDED_ID, REFUND_ID, "SUCCESS", null, "CAPTUREE",
                        AMOUNT, REFUND_AMOUNT, null, RESPONDED_AT));

        // BIN inconnu : demande journalisée sans émetteur, refusée par le switch lui-même.
        TransactionJournalEntry unknownBin = mock(TransactionJournalEntry.class);
        when(journalService.findOrRecordRequest(
                argThat(r -> r != null && UNKNOWN_BIN_ID.equals(r.transactionId())), isNull()))
                .thenReturn(new IdempotentJournalResult(unknownBin, false));
    }

    /**
     * Vérifie que la requête transmise à l'émetteur conserve le transactionId, reporte le montant
     * en centimes à l'identique, garde devise/canal/horodatage et mappe fidèlement card et merchant.
     */
    private static boolean routedAs(IssuerAuthorizationRequest request, UUID transactionId) {
        return request != null
                && transactionId.equals(request.transactionId())
                && PAN.equals(request.pan())
                && request.amountCents() == AMOUNT
                && CURRENCY.equals(request.currency())
                && CHANNEL.equals(request.channel())
                && MERCHANT_ID.equals(request.merchantId())
                && MERCHANT_COUNTRY.equals(request.merchantCountry())
                && CVV.equals(request.cvv())
                && request.expiryMonth() == EXPIRY_MONTH
                && request.expiryYear() == EXPIRY_YEAR
                && REQUESTED_AT.equals(request.requestedAt());
    }

    /**
     * CFL-41 : fournit un {@link TimeLimiterRegistry} avec un timeout très long (1 h) pour que
     * les tests de contrat ne soient jamais interrompus par le TimeLimiter.
     * Ce bean est injecté dans {@link AuthorizationRoutingService} à la construction du contexte.
     */
    @TestConfiguration
    static class TimeLimiterTestConfig {
        @Bean
        TimeLimiterRegistry timeLimiterRegistry() {
            return TimeLimiterRegistry.of(
                    TimeLimiterConfig.custom().timeoutDuration(Duration.ofHours(1)).build());
        }

        /** CFL-42 : disjoncteur neuf, donc fermé. */
        @Bean
        IssuerCircuitBreaker issuerCircuitBreaker() {
            return new IssuerCircuitBreaker(CircuitBreakerRegistry.ofDefaults());
        }

        /** CFL-63 : PaymentMetrics requiert un MeterRegistry absent du slice @WebMvcTest. */
        @Bean
        PaymentMetrics paymentMetrics() {
            return new PaymentMetrics(new SimpleMeterRegistry());
        }
    }

    /**
     * Gardes appliquées à toutes les réponses des contrats via le {@link MockMvc} injecté dans
     * {@link RestAssuredMockMvc} : absence stricte des clés sensibles, invariants métier et
     * journalisation (CFL-39 : demande journalisée avant l'appel émetteur, réponse journalisée
     * après, avec les valeurs exactes attendues et un unique appel émetteur).
     *
     * <p>Comme {@code AcquirerAuthorizationResponse} sérialise les champs nuls, les invariants
     * vérifient la <em>valeur</em> nulle et non l'absence de clé.
     */
    @TestConfiguration
    static class ContractResponseGuards {

        @Bean
        MockMvcBuilderCustomizer contractResponseGuards(
                IssuerClient issuerClient,
                TransactionJournalService journalService
        ) {
            return builder -> builder
                    .alwaysExpect(jsonPath("$..pan").doesNotHaveJsonPath())
                    .alwaysExpect(jsonPath("$..cvv").doesNotHaveJsonPath())
                    .alwaysExpect(jsonPath("$..cvv2").doesNotHaveJsonPath())
                    .alwaysExpect(jsonPath("$..cryptogram").doesNotHaveJsonPath())
                    .alwaysExpect(jsonPath("$..token").doesNotHaveJsonPath())
                    .alwaysExpect(jsonPath("$..otp").doesNotHaveJsonPath())
                    .alwaysExpect(businessInvariantsAndJournal(issuerClient, journalService));
        }

        private static ResultMatcher businessInvariantsAndJournal(
                IssuerClient issuerClient,
                TransactionJournalService journalService
        ) {
            return result -> {
                int statusCode = result.getResponse().getStatus();
                String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);

                // Rejet de validation : rien n'est journalisé ni envoyé à l'émetteur.
                if (statusCode == 400) {
                    verifyNoMoreInteractions(issuerClient, journalService);
                    return;
                }
                // Au-delà, on ne juge que les réponses métier 200.
                if (statusCode != 200 || body == null || body.isBlank()) {
                    return;
                }

                UUID txId = UUID.fromString((String) JsonPath.read(body, "$.transactionId"));
                if (verifiedOperation(txId, issuerClient, journalService)) {
                    return;
                }
                String status = (String) JsonPath.read(body, "$.status");
                Object declineCode = readOrNull(body, "$.declineCode");
                Object authorizationCode = readOrNull(body, "$.authorizationCode");

                // Invariants métier côté réponse (valeur nulle, champs nuls sérialisés).
                if ("AUTORISEE".equals(status)) {
                    if (declineCode != null) {
                        throw new AssertionError("AUTORISEE ne doit pas porter de declineCode");
                    }
                    if (authorizationCode == null) {
                        throw new AssertionError("AUTORISEE doit porter un authorizationCode");
                    }
                } else if ("REFUSEE".equals(status)) {
                    if (authorizationCode != null) {
                        throw new AssertionError("REFUSEE ne doit pas porter d'authorizationCode");
                    }
                } else if ("EN_ATTENTE".equals(status)) {
                    if (authorizationCode != null) {
                        throw new AssertionError("EN_ATTENTE ne doit pas porter d'authorizationCode");
                    }
                    if (declineCode != null) {
                        throw new AssertionError("EN_ATTENTE ne doit pas porter de declineCode");
                    }
                }

                // CFL-70 : capture — lecture du journal, unique appel de capture à l'émetteur avec le
                // montant exact, puis journalisation de la réponse CAPTUREE.
                if ("CAPTUREE".equals(status)) {
                    if (declineCode != null) {
                        throw new AssertionError("CAPTUREE ne doit pas porter de declineCode");
                    }
                    InOrder captureOrder = inOrder(journalService, issuerClient);
                    captureOrder.verify(journalService).findByTransactionId(txId);
                    captureOrder.verify(issuerClient, times(1)).capture(eq("issuer-service"), eq(txId), eq(AMOUNT));
                    // CFL-61 : la capture acceptée est journalisée avec son montant (compensation).
                    captureOrder.verify(journalService).recordCapture(
                            txId, TransactionStatus.CAPTUREE, AMOUNT, RESPONDED_AT);
                    verifyNoMoreInteractions(issuerClient, journalService);
                    return;
                }

                // CFL-39/CFL-40 : ordre + valeurs exactes de journalisation, et unique appel émetteur.
                // findOrRecordRequest remplace recordRequest dans le chemin nominal depuis CFL-40.
                TransactionStatus expectedStatus = TransactionStatus.valueOf(status);
                InOrder inOrder = inOrder(journalService, issuerClient);
                inOrder.verify(journalService).findOrRecordRequest(
                        argThat(request -> request != null && txId.equals(request.transactionId())),
                        eq("issuer-service"));
                inOrder.verify(issuerClient, times(1)).authorize(
                        eq("issuer-service"),
                        argThat(request -> request != null && txId.equals(request.transactionId())));
                if ("AUTORISEE".equals(status)) {
                    inOrder.verify(journalService).recordResponse(
                            eq(txId), eq(expectedStatus), isNull(), eq("A1B2C3"), eq(RESPONDED_AT));
                } else if ("REFUSEE".equals(status)) {
                    inOrder.verify(journalService).recordResponse(
                            eq(txId), eq(expectedStatus), eq("SOLDE_INSUFFISANT"), isNull(),
                            eq(RESPONDED_AT));
                } else if ("EN_ATTENTE".equals(status)) {
                    // CFL-40 : l'échéance de l'OTP est conservée pour répondre à l'identique à un doublon.
                    inOrder.verify(journalService).recordResponse(
                            eq(txId), eq(expectedStatus), isNull(), isNull(), eq(RESPONDED_AT), eq(OTP_EXPIRES_AT));
                }

                // Aucune interaction supplémentaire non vérifiée sur l'émetteur ni le journal.
                verifyNoMoreInteractions(issuerClient, journalService);
            };
        }

        /**
         * OTP, annulation, remboursement et BIN inconnu : appels exacts attendus (ordre, valeurs, aucun appel
         * en plus). Renvoie {@code false} pour les autres scénarios, vérifiés par la suite.
         */
        private static boolean verifiedOperation(
                UUID txId, IssuerClient issuerClient, TransactionJournalService journalService) {
            InOrder order = inOrder(journalService, issuerClient);
            if (UNKNOWN_BIN_ID.equals(txId)) {
                order.verify(journalService).findOrRecordRequest(
                        argThat(request -> request != null && txId.equals(request.transactionId())), isNull());
                order.verify(journalService).recordResponse(eq(txId), eq(TransactionStatus.REFUSEE),
                        eq("BANQUE_INDISPONIBLE"), isNull(), any(Instant.class));
            } else if (OTP_VALID_ID.equals(txId)) {
                order.verify(journalService).findByTransactionId(txId);
                order.verify(issuerClient).submitOtp(ISSUER_SERVICE, txId, "482913");
                order.verify(journalService).recordResponse(eq(txId), eq(TransactionStatus.AUTORISEE), isNull(),
                        eq(AUTHORIZATION_CODE), eq(RESPONDED_AT));
            } else if (CANCELLED_ID.equals(txId)) {
                order.verify(journalService).findByTransactionId(txId);
                order.verify(issuerClient).reverse(ISSUER_SERVICE, txId, "CANCELLATION");
                order.verify(journalService).recordResponse(eq(txId), eq(TransactionStatus.ANNULEE), isNull(),
                        isNull(), eq(RESPONDED_AT));
            } else if (REFUNDED_ID.equals(txId)) {
                order.verify(journalService).findByTransactionId(txId);
                order.verify(issuerClient).refund(ISSUER_SERVICE, txId, REFUND_ID, REFUND_AMOUNT);
                order.verify(journalService).recordRefund(
                        txId, REFUND_ID, TransactionStatus.CAPTUREE, REFUND_AMOUNT, RESPONDED_AT);
            } else {
                return false;
            }
            verifyNoMoreInteractions(issuerClient, journalService);
            return true;
        }

        private static Object readOrNull(String body, String path) {
            try {
                return JsonPath.read(body, path);
            } catch (PathNotFoundException absent) {
                return null;
            }
        }
    }
}
