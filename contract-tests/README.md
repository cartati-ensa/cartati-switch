# Tests de contrat fournisseur — switch B (CFL-25, lot 2)

Interface couverte : **A -> B**, `POST /api/v1/authorizations`, d'après le contrat OpenAPI
`contracts/acquirer-to-switch.yaml`. Outil : Spring Cloud Contract 4.1.4 (MockMvc, JUnit 5).

Ces tests sont isolés sous le profil Maven `contract-tests` du module `switch-service` :
hors profil, aucune dépendance SCC n'est ajoutée et le build/packaging reste inchangé.

## Organisation

- `java/com/cartati/switching/contract/AuthorizationContractBase.java` — base des tests générés.
  Tranche `@WebMvcTest` : contrôleur, `AuthorizationRoutingService` et `BinRoutingService`
  **réels** ; `IssuerClient` et `TransactionJournalService` **mockés**. Routage BIN rendu
  déterministe via `@TestPropertySource` (`bin-to-issuer.400000=issuer-service`).
- `contracts/switch/*.yml` — contrats YAML (corps imbriqué `card` / `merchant`, `amount` en
  centimes, en-tête `X-Transaction-Id` aligné sur le `transactionId` du corps ; UUID v4 fictifs,
  PAN fictif Luhn-valide de BIN 400000).

## Lancer les tests

Depuis la racine du dépôt `cartati-switch` :

```bash
# build standard (sans SCC) — doit rester inchangé
mvn -B clean verify

# tests de contrat : génère les tests MockMvc, les exécute, puis package le JAR de stubs
mvn -B -Pcontract-tests clean verify
```

Artefacts générés par `-Pcontract-tests verify` :

- tests fournisseur : `switch-service/target/generated-test-sources/contracts/.../SwitchContractVerifierTest.java` ;
- mappings WireMock : `switch-service/target/stubs/META-INF/com.cartati/switch-service/0.1.0-SNAPSHOT/mappings/switch/*.json` ;
- **JAR de stubs** : `switch-service/target/switch-service-stubs.jar`
  (contient `META-INF/com.cartati/switch-service/0.1.0-SNAPSHOT/{contracts,mappings}/switch/`),
  publiable pour les tests consommateur côté A.

La phase `test` (hors `verify`) suffit à exécuter les contrats mais ne package pas le JAR de stubs :

```bash
mvn -B -Pcontract-tests test
```

## Vérifications de conformité réalisées

Les stubs du mock `IssuerClient` sont **restrictifs** (`argThat`) : la requête B -> C doit
conserver `transactionId`, reporter `amount` vers `amountCents` à l'identique, garder la devise
`MAD`, le canal, l'horodatage `requestedAt`, et mapper fidèlement `card` et `merchant`. Toute
déviation ne correspond à aucun stub (l'émetteur renvoie `null`) et le contrat échoue — la
conformité n'est donc pas masquée par un mock permissif.

Gardes transverses sur **toutes** les réponses (`ContractResponseGuards`) :

- absence stricte des clés sensibles : `pan`, `cvv`, `cvv2`, `cryptogram`, `token`, `otp`
  (les champs légitimes `otpRequired` / `otpExpiresAt` ne sont pas concernés) ;
- invariants métier : `AUTORISEE` sans `declineCode` et avec `authorizationCode` ;
  `REFUSEE` / `EN_ATTENTE` sans `authorizationCode` ; `EN_ATTENTE` sans `declineCode` ;
- journalisation (CFL-39), par scénario, avec `InOrder` Mockito : `recordRequest` **avant**
  `IssuerClient.authorize` (appelé **exactement une fois**), puis `recordResponse` **après**,
  en vérifiant les valeurs exactes attendues (`transactionId`, statut, `declineCode`,
  `authorizationCode`, `respondedAt`) ;
- conservation effective : `maskedPan`, `authorizationCode`, `respondedAt` et `otpExpiresAt`
  renvoyés par l'émetteur sont assertés **à l'identique** (égalité de valeur, pas seulement de
  format).

> Note : `AcquirerAuthorizationResponse` sérialise les champs nuls ; les invariants vérifient donc
> la *valeur* nulle (`declineCode: null`), pas l'absence de clé.

## Portée et limites des tests

Ces tests valident uniquement la **frontière HTTP A -> B** du switch (contrôleur + routage +
routage BIN réels), avec l'émetteur (`IssuerClient`) et le journal (`TransactionJournalService`)
**mockés**. Ils **n'exercent pas** :

- l'émetteur réel C (aucun appel réseau sortant réel) ;
- la persistance réelle du journal (JPA/PostgreSQL) ni l'intégrité en base ;
- l'idempotence sur `transactionId` ni la cohérence concurrente ;
- les timeouts / indisponibilités réseau et la résilience (circuit breaker).

`print = NONE` désactive l'affichage par MockMvc des corps de requête/réponse (PAN/CVV fictifs)
en cas d'échec ; c'est une précaution de journalisation, **pas** une garantie générale d'absence
de fuite de données sensibles.

## Scénarios

Les six scénarios ci-dessous découlent du **contrat OpenAPI A -> B** (défini par CFL-21) que ces
tests visent à vérifier ; ils ne sont **pas** énumérés explicitement dans le ticket Jira CFL-25
(« tests de contrat »).

### Réalisés (build vert)

1. **Autorisation acceptée** — `01_authorization_approved.yml` : 200 `AUTORISEE`,
   `authorizationCode`, `amount` conservé, `maskedPan`.
2. **Refus solde insuffisant** — `02_authorization_declined.yml` : 200 `REFUSEE` /
   `SOLDE_INSUFFISANT`, sans `authorizationCode`.
3. **OTP requis** — `03_authorization_otp_pending.yml` : 200 `EN_ATTENTE`, `otpRequired=true`,
   `otpExpiresAt` présent, sans `authorizationCode`.

### Bloqués (non implémentés — correction métier à coordonner)

Ces scénarios figurent au contrat OpenAPI A -> B mais ne peuvent pas aboutir contre le code actuel
du switch. Ils ne sont **pas** écrits en contrat afin de ne pas introduire de test rouge ni masquer
l'écart par un mock. Ils relèvent de tickets métier distincts, à coordonner, et ne doivent pas
anticiper CFL-40/41/45.

4. **Montant invalide -> 400.** `AuthorizationController` n'annote pas le corps avec `@Valid`,
   les DTO ne portent aucune contrainte, et aucun `@ControllerAdvice` ne produit de
   `application/problem+json`. Un montant invalide n'est donc pas rejeté en 400 par la couche web.
   Constat complémentaire : `TransactionJournalEntry` **rejette déjà** les montants non positifs
   au moment de la persistance (validation d'entité), mais cette protection n'a **pas** de
   traduction HTTP conforme (400 + `code=VALIDATION_ERROR`) établie côté contrôleur ; le
   comportement HTTP d'un montant invalide n'est donc pas défini par un test exécuté.
   *Requis pour débloquer* : `@Valid` + contraintes de validation + gestionnaire global
   `problem+json`.

5. **Incohérence `transactionId` (en-tête vs corps) -> 400.** Le contrôleur lève bien une
   `IllegalArgumentException` en cas de mismatch, mais sans gestionnaire d'exceptions cette
   exception n'est pas traduite en 400 `problem+json`. Le comportement HTTP effectif n'a pas été
   établi par un test exécuté dans ce lot. *Requis pour débloquer* : gestionnaire global mappant
   le mismatch vers 400 `problem+json`.

6. **BIN inconnu -> refus avec code conforme.** Pour un BIN non routé, le switch renvoie
   200 `REFUSEE` mais avec `declineCode = null` (refus sans code). Le contrat A -> B attend un
   refus explicite avec un `declineCode` conforme à l'énumération. Un contrat correct exigerait un
   `declineCode` non nul ; il échouerait contre le code actuel. Le scénario est donc **bloqué** et
   documenté ici plutôt que verrouillé sur le comportement actuel. *Requis pour débloquer* :
   attribuer un `declineCode` conforme au refus pour BIN inconnu.
