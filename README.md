# cartati-switch

**Équipe B (Switch)** — Malika, Salma
Projet SOA CARTATI · Jira : clé **CFL** · board « CFL – Équipe B (Switch) »

## Modules
| Dossier | Port | Rôle |
|---------|------|------|
| `switch-service/` | 8083 | Routage BIN, journal, idempotence, timeout/reversal, circuit breaker, anti-fraude, compensation |
| `token-service/` | 8084 | Tokenisation et cryptogramme |
| `contracts/` | — | Contrat A→B + format du fichier de compensation (propriété de B) |
| `kafka/` | — | Création des topics et Compose de la VM (doc : `contracts/kafka-topics.md`) |
| `zipkin/` | — | Zipkin sur la VM (doc : `contracts/tracing.md`) |
| `contract-tests/` | — | Tests de contrat (CFL-25) |



## Place dans la chaîne
`merchant-service` (A) → **switch-service** (B, routage par BIN, journal avec le `transactionId` partagé) →
`issuer-service` (C). Le switch relaie aussi la lecture d'état et la soumission d'OTP. Schéma et parcours de
démonstration : `cartati-acquirer/docs/demo.md`.

## Lancer en local
```bash
cp .env.example .env          # puis remplir les mots de passe
docker compose up -d          # Postgres + Kafka + Zipkin
mvn clean install
mvn -pl <module> spring-boot:run
```
Eureka (dépôt `cartati-acquirer/socle`) doit tourner sur 8761.

## Règles de travail
- Branche : `feature/CFL-xx-description` · commit : `CFL-xx message` · PR : `CFL-xx titre`
- Pas de push sur `main` : PR + 1 approbation d'un autre membre
- Aucun secret dans Git (`.env` est ignoré)
