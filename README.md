# cartati-switch

**Équipe B (Switch)** — Malika, Salma
Projet SOA CARTATI · Jira : clé **CFL** · board « CFL – Équipe B (Switch) »

## Modules
| Dossier | Port | Rôle |
|---------|------|------|
| `switch-service/` | 8083 | Routage BIN, journal, idempotence, timeout/reversal, circuit breaker, anti-fraude, compensation |
| `token-service/` | 8084 | Tokenisation et cryptogramme à usage unique (doc : `contracts/tokenization.md`) |
| `contracts/` | — | Contrat A→B + format du fichier de compensation (propriété de B) |
| `kafka/` | — | Création des topics et Compose de la VM (doc : `contracts/kafka-topics.md`) |
| `zipkin/` | — | Zipkin sur la VM (doc : `contracts/tracing.md`) |
| `contract-tests/` | — | Tests de contrat (CFL-25) |



## Place dans la chaîne
`merchant-service` (A) → **switch-service** (B, routage par BIN, journal avec le `transactionId` partagé) →
`issuer-service` (C). Le switch relaie aussi la lecture d'état et la soumission d'OTP. Schéma et parcours de
démonstration : `cartati-acquirer/docs/demo.md`.

## Anti-fraude (CFL-44, CFL-75)
Trois règles refusent à elles seules : montant, pays, fréquence. Ensuite, un score additionne des indices tirés du
journal ; à partir de 100, le paiement est refusé (`SUSPICION_FRAUDE`) sans appeler la banque.

| Indice | Points | Quand |
|--------|--------|-------|
| `REFUS_REPETES` | 20 par refus | Carte refusée par la banque dans les 10 dernières minutes (pannes non comptées) |
| `MONTANT_INHABITUEL` | 40 | Au moins 5 fois la moyenne de la carte et 1 000 MAD, après 5 paiements acceptés en 30 jours |
| `PETIT_PUIS_GROS` | 40 | 20 MAD ou moins accepté, puis 1 000 MAD ou plus dans les 10 minutes |
| `COMMERCANTS_MULTIPLES` | 40 | 3 autres commerçants en 10 minutes |
| `CARTES_EN_SERIE` | 60 | 6 cartes différentes refusées chez le même commerçant en 10 minutes |
| `NUIT` | 20 | Entre 1 h et 5 h au Maroc |

Réglages : `cartati.switch.fraud` dans `application.yml`. Le score et les indices sont dans `transaction_journal`
(`risk_score`, `risk_signals`) et dans les logs, jamais dans la réponse à A.

## Paiement par QR code (CFL-45)
Le téléphone n'a jamais le numéro de carte : son QR contient un token et un cryptogramme, valable pour un seul
paiement pendant 2 minutes. Le switch les échange contre la carte auprès de `token-service`, puis le paiement suit le
chemin normal, anti-fraude comprise.

- Cryptogramme déjà utilisé, expiré ou inconnu : `REFUSEE` / `SUSPICION_FRAUDE`, sans appeler la banque.
- Expliquer un rejeu (par qui et quand) : `GET /api/v1/cryptogram-attempts/{transactionId}` sur `token-service`.
- `token-service` arrêté : 503 pour les paiements par QR, les paiements par carte continuent.
- Le PAN est chiffré en base. Les routes de `token-service` restent internes, jamais exposées par la Gateway.

## Lancer en local
```bash
cp .env.example .env          # puis remplir les mots de passe et TOKEN_ENCRYPTION_KEY (openssl rand -base64 32)
docker compose up -d          # Postgres + Kafka + Zipkin
mvn clean install
mvn -pl <module> spring-boot:run
```
Eureka (dépôt `cartati-acquirer/socle`) doit tourner sur 8761.

## Règles de travail
- Branche : `feature/CFL-xx-description` · commit : `CFL-xx message` · PR : `CFL-xx titre`
- Pas de push sur `main` : PR + 1 approbation d'un autre membre
- Aucun secret dans Git (`.env` est ignoré)
