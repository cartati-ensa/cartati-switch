# Tests de contrat — switch B (CFL-25)

Ce dossier regroupe les tests de contrat du switch, isolés sous le profil Maven `contract-tests`
du module `switch-service` (hors profil : aucune dépendance SCC ajoutée, build/packaging inchangés) :

- **Fournisseur A -> B** (lot 2) — section ci-dessous ;
- **Consommateur B -> C** (lot 3B) — voir [« Tests de contrat consommateur B -> C »](#tests-de-contrat-consommateur-b---c-cfl-25-lot-3b).

## Tests de contrat fournisseur — A -> B (lot 2)

Interface couverte : **A -> B**, `POST /api/v1/authorizations`, d'après le contrat OpenAPI
`contracts/acquirer-to-switch.yaml`. Outil : Spring Cloud Contract 4.1.4 (MockMvc, JUnit 5).

## Organisation

- `java/com/cartati/switching/contract/AuthorizationContractBase.java` — base des tests générés.
  Tranche `@WebMvcTest` : contrôleur, `AuthorizationRoutingService` et `BinRoutingService`
  **réels** ; `IssuerClient` et `TransactionJournalService` **mockés**. Routage BIN rendu
  déterministe via `@TestPropertySource` (`bin-to-issuer.400000=issuer-service`).
- `contracts/switch/*.yml` — contrats YAML (corps imbriqué `card` / `merchant`, `amount` en
  centimes, en-tête `X-Transaction-Id` aligné sur le `transactionId` du corps ; UUID v4 fictifs,
  PAN fictif Luhn-valide de BIN 400000). Les fichiers sont **sans préfixe numérique** (p. ex.
  `authorization_approved.yml`, et non `01_...`) : la convention SCC « numéro suivi d'un
  underscore » regrouperait sinon les contrats d'un même dossier en un **scénario WireMock
  ordonné** (`scenarioName` + `requiredScenarioState`/`newScenarioState`), forçant un consommateur
  du JAR de stubs à les rejouer dans l'ordre. Noms neutres ⇒ **trois stubs indépendants**, appelables
  dans n'importe quel ordre.

## Lancer les tests

Depuis la racine du dépôt `cartati-switch` :

```bash
# build standard (sans SCC) — doit rester inchangé
mvn -B clean verify
```

> **Important** : depuis le lot 3B, le profil `contract-tests` exécute **aussi** les tests
> consommateurs **B → C**. Ceux-ci exigent que les **stubs Maven de l'émetteur C** soient
> **préalablement installés en local** (`~/.m2`) — voir
> [« Prérequis : stubs de C dans le dépôt Maven local »](#prérequis--stubs-de-c-dans-le-dépôt-maven-local).

```bash
# tests de contrat (fournisseur A→B + consommateur B→C) :
# génère/exécute les tests, puis package le JAR de stubs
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

1. **Autorisation acceptée** — `authorization_approved.yml` : 200 `AUTORISEE`,
   `authorizationCode`, `amount` conservé, `maskedPan`.
2. **Refus solde insuffisant** — `authorization_declined.yml` : 200 `REFUSEE` /
   `SOLDE_INSUFFISANT`, sans `authorizationCode`.
3. **OTP requis** — `authorization_otp_pending.yml` : 200 `EN_ATTENTE`, `otpRequired=true`,
   `otpExpiresAt` présent, sans `authorizationCode`.
4. **Capture totale (CFL-70)** — `capture_captured.yml` : `POST /api/v1/authorizations/{id}/capture`,
   200 `CAPTUREE`, `amount` et `capturedAmount` conservés en centimes, `maskedPan`, sans `declineCode`.
   Côté fournisseur, la base vérifie la lecture du journal, l'unique appel de capture à l'émetteur avec
   le montant exact et la journalisation de la réponse.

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

---

# Tests de contrat consommateur B -> C (CFL-25, lot 3B)

Interface couverte : **B -> C**, `POST /api/v1/authorizations`, d'après le contrat OpenAPI
`cartati-issuer/contracts/switch-to-issuer.yaml` (CFL-22). On vérifie que le **vrai** client HTTP du
switch sait émettre une requête conforme à C et interpréter sa réponse.

## Principe

- On exerce le **vrai** `IssuerClient` de production, construit avec le `RestClient.Builder`
  **`@LoadBalanced`** réel (`config/IssuerClientConfig`). Aucun mock d'`IssuerClient` ni de
  `RestClient`, aucun mapping WireMock écrit à la main.
- Les stubs WireMock **réellement générés par l'émetteur C** sont rejoués par **Spring Cloud Contract
  Stub Runner** en mode **LOCAL**, sur **port dynamique**. Spring Cloud LoadBalancer résout le nom
  logique `http://issuer-service/...` (serviceId = artifactId du JAR de stubs) vers ce port — comme en
  production, mais sans Eureka.
- **Contexte minimal et isolé** : `java/com/cartati/consumer/IssuerClientConsumerContractTest.java`.
  La config est une `@Configuration` *primaire* fournie via `classes` (empêche le chargement de
  `SwitchServiceApplication`, de JPA et de PostgreSQL) ; le test vit dans `com.cartati.consumer`, hors
  du package de balayage de l'application (`com.cartati.switching`), donc non détectable par les autres
  tests. Eureka est désactivé par propriété. Données exclusivement fictives.

## Prérequis : stubs de C dans le dépôt Maven local

Le JAR de stubs de l'émetteur doit être présent dans `~/.m2` avec sa **version explicite**
`0.1.0-SNAPSHOT` et le classifier `stubs`. Depuis le dépôt **`cartati-issuer`** :

```bash
# génère les tests fournisseurs de C, régénère puis installe le JAR de stubs dans ~/.m2
mvn -B -Pcontract-tests clean install
# -> installe com.cartati:issuer-service:0.1.0-SNAPSHOT:stubs
```

> `0.1.0-SNAPSHOT` est une version **mutable** : toujours réinstaller depuis un `cartati-issuer`
> propre et à jour avant de lancer les tests consommateurs, pour ne pas rejouer d'anciens stubs.

## Lancer les tests (depuis `cartati-switch`)

```bash
# fournisseur (A->B) + consommateur (B->C) + tests ordinaires
mvn -B -Pcontract-tests clean verify

# build ordinaire (hors profil) : ni fournisseur ni consommateur ne s'exécutent
mvn -B clean verify
```

L'exécution Surefire dédiée `consumer-contract-tests` (`**/*ConsumerContractTest.java`,
`failIfNoTests=true`) fait échouer le build si aucun test consommateur n'est découvert ; l'absence du
JAR de stubs fait échouer le contexte Spring (`No stubs or contracts were found for [...]`).

## Scénarios (build vert)

1. **Autorisation acceptée** — 200 `AUTORISEE`, `authorizationCode=A1B2C3`,
   `authorizedAmountCents=12550`, `maskedPan`, `respondedAt` désérialisé en `Instant`, `declineCode`
   nul, `otpRequired=false`.
2. **Refus métier** — 200 `REFUSEE` / `SOLDE_INSUFFISANT` (pas une exception HTTP), `transactionId`
   conservé, `authorizationCode` nul, champs OTP nuls/false.
3. **Montant invalide** — 400 `application/problem+json` : vérifie **strictement** le statut `400`
   (un 404 de stub non apparié ferait échouer le test, jamais réussir), le `Content-Type` compatible
   `application/problem+json`, et le corps JSON structuré (`code=VALIDATION_ERROR`, `detail` non vide).

## Correctif de production associé

Les tests consommateurs ont révélé que `IssuerClientConfig` construisait son `RestClient` via
`RestClient.builder()` « nu », qui sérialisait les `Instant` en **timestamp epoch** au lieu d'**ISO-8601
UTC** — non conforme au contrat B -> C. Correctif minimal et idiomatique : utiliser
`RestClientBuilderConfigurer` pour appliquer les `HttpMessageConverters` de Spring Boot
(`ObjectMapper` partagé, dates ISO), en préservant `@LoadBalanced` et l'ordre des convertisseurs.

## Portée et limites

- **Scénario « transactionId mismatch » non reproductible** ici : `IssuerClient` construit l'en-tête
  `X-Transaction-Id` à partir du `transactionId` du corps ; l'incohérence est impossible sans modifier
  le code de production. Ce cas reste couvert côté *fournisseur* de C.
- **OTP B -> C non couvert** : aucun stub OTP n'existe encore chez C → à traiter avec **CFL-48**.
- Ces tests prouvent le **contrat HTTP** (forme de la requête et interprétation de la réponse). Ils ne
  valident **pas** la découverte Eureka de production (remplacée par la résolution « stubbée »), ni un
  **rejet effectif par le véritable émetteur**, qui n'est pas appelé directement.
- Stub Runner journalise les corps de requête (données **fictives**) à un niveau verbeux pendant les
  tests ; aucune donnée réelle n'est exposée.

## Partage des stubs : état actuel

Pour l'instant, les stubs de C sont partagés **uniquement par installation locale** dans `~/.m2`
(`mvn -Pcontract-tests clean install` côté `cartati-issuer`). Il n'existe **pas encore** de dépôt Maven
distant (GitHub Packages Maven, à distinguer de GHCR pour les images Docker) ni d'intégration CI
opérationnelle : les étapes de tests de contrat restent **commentées** dans les Jenkinsfile.
**L'intégration Jenkins n'est donc pas terminée** ; versionnage immuable et partage distant restent à
coordonner dans **CFL-27** (avec Malika).
