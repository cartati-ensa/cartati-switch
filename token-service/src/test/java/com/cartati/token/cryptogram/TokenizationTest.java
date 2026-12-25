package com.cartati.token.cryptogram;

import com.cartati.token.token.CardTokenRepository;
import com.cartati.token.token.PanCipher;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** CFL-45, de bout en bout par HTTP avec une vraie base : les trois critères d'acceptation. */
@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ExtendWith(OutputCaptureExtension.class)
class TokenizationTest {

    private static final String PAN = "4000001234567899";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private CardTokenRepository tokens;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void tokenIsExchangedForThePan_andThePanIsNeitherReturnedNorStoredNorLogged(CapturedOutput output) throws Exception {
        String created = body(201, "/api/v1/tokens", card(PAN));
        assertFalse(created.contains(PAN));
        String token = json.readTree(created).get("token").asText();
        assertEquals("400000******7899", json.readTree(created).get("maskedPan").asText());

        assertFalse(tokens.findById(token).orElseThrow().getEncryptedPan().contains(PAN));
        JsonNode result = pay(token, cryptogram(token), UUID.randomUUID(), "M-0001", "TPE-01");

        assertEquals("ACCEPTE", result.get("result").asText());
        assertEquals(PAN, result.get("pan").asText());
        assertEquals(9, result.get("expiryMonth").asInt());
        assertEquals(2028, result.get("expiryYear").asInt());
        assertFalse(output.getAll().contains(PAN));
    }

    @Test
    void replayIsRefused_andWeKnowWhoAndWhen() throws Exception {
        String token = token();
        String cryptogram = cryptogram(token);
        UUID first = UUID.randomUUID();
        UUID replay = UUID.randomUUID();
        pay(token, cryptogram, first, "M-0001", "TPE-01");

        JsonNode refused = pay(token, cryptogram, replay, "M-0666", "TPE-99");

        assertEquals("REJEU", refused.get("result").asText());
        assertFalse(refused.has("pan"));
        JsonNode story = json.readTree(mvc.perform(get("/api/v1/cryptogram-attempts/" + replay))
                .andReturn().getResponse().getContentAsString()).get(0);
        assertEquals("REJEU", story.get("result").asText());
        assertEquals("M-0666", story.at("/presentedBy/merchantId").asText());
        assertEquals("TPE-99", story.at("/presentedBy/terminalId").asText());
        assertEquals(first.toString(), story.at("/firstUse/transactionId").asText());
        assertEquals("M-0001", story.at("/firstUse/merchantId").asText());
        assertFalse(Instant.parse(story.at("/presentedBy/at").asText())
                .isBefore(Instant.parse(story.at("/firstUse/at").asText())));
    }

    /** La réponse s'est perdue et le switch renvoie le même paiement : ce n'est pas un rejeu. */
    @Test
    void samePaymentSentAgainGetsTheSameAnswer() throws Exception {
        String token = token();
        String cryptogram = cryptogram(token);
        UUID payment = UUID.randomUUID();
        JsonNode first = pay(token, cryptogram, payment, "M-0001", "TPE-01");

        assertEquals(first, pay(token, cryptogram, payment, "M-0001", "TPE-01"));
        assertEquals("REJEU", pay(token, cryptogram, payment, "M-0666", "TPE-01").get("result").asText());
    }

    @Test
    void simultaneousPaymentsWithTheSameCryptogram_onlyOneIsAccepted() throws Exception {
        String token = token();
        String cryptogram = cryptogram(token);
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            List<Callable<String>> payments = IntStream.range(0, 8).<Callable<String>>mapToObj(i -> () ->
                    pay(token, cryptogram, UUID.randomUUID(), "M-0001", "TPE-01").get("result").asText()).toList();
            int accepted = 0;
            for (Future<String> payment : pool.invokeAll(payments)) {
                if ("ACCEPTE".equals(payment.get())) {
                    accepted++;
                } else {
                    assertEquals("REJEU", payment.get());
                }
            }
            assertEquals(1, accepted);
        }
    }

    @Test
    void expiredUnknownOrForeignCryptogramIsRefused() throws Exception {
        String token = token();
        String expired = cryptogram(token);
        jdbc.update("update payment_cryptogram set expires_at = ? where token = ?",
                Timestamp.from(Instant.now().minusSeconds(1)), token);

        assertEquals("EXPIRE", pay(token, expired, UUID.randomUUID(), "M-0001", null).get("result").asText());
        assertEquals("INCONNU", pay(token, "FFFFFFFFFFFF", UUID.randomUUID(), "M-0001", null).get("result").asText());
        assertEquals("INCONNU", pay(token, cryptogram(token()), UUID.randomUUID(), "M-0001", null)
                .get("result").asText());
    }

    @Test
    void invalidRequestIsA400_andTheCardNumberIsNotLogged(CapturedOutput output) throws Exception {
        String wrongPan = "40000012345678991"; // un chiffre de trop
        assertFalse(body(400, "/api/v1/tokens", card(wrongPan)).contains(wrongPan));
        body(400, "/api/v1/tokens", "{\"pan\":" + wrongPan + "9");
        body(404, "/api/v1/tokens/tok_inconnu/cryptograms", "");
        assertFalse(output.getAll().contains("400000123456"));
    }

    @Test
    void missingOrShortKeyPreventsStartup() {
        assertThrows(IllegalStateException.class, () -> new PanCipher(""));
        assertThrows(IllegalStateException.class, () -> new PanCipher("Y291cnQ="));
        assertThrows(IllegalStateException.class, () -> new PanCipher("pas du base64 !"));
    }

    private static String card(String pan) {
        return "{\"pan\":\"" + pan + "\",\"expiryMonth\":9,\"expiryYear\":2028}";
    }

    private String token() throws Exception {
        return json.readTree(body(201, "/api/v1/tokens", card(PAN))).get("token").asText();
    }

    private String cryptogram(String token) throws Exception {
        return json.readTree(body(201, "/api/v1/tokens/" + token + "/cryptograms", "")).get("cryptogram").asText();
    }

    private JsonNode pay(String token, String cryptogram, UUID transactionId, String merchant, String terminal)
            throws Exception {
        return json.readTree(body(200, "/api/v1/detokenizations", json.createObjectNode()
                .put("token", token).put("cryptogram", cryptogram).put("transactionId", transactionId.toString())
                .put("merchantId", merchant).put("terminalId", terminal).toString()));
    }

    private String body(int expectedStatus, String path, String content) throws Exception {
        var response = mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(content))
                .andReturn().getResponse();
        assertEquals(expectedStatus, response.getStatus());
        return response.getContentAsString();
    }
}
