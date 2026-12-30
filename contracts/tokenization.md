# Tokenisation et cryptogramme (CFL-45)

Pour payer avec un téléphone, le QR code ne contient pas le numéro de carte, mais :

- un **token**, qui remplace la carte et n'a aucune valeur seul ;
- un **cryptogramme**, valable pour **un seul paiement** pendant **2 minutes**.

```
Banque (C) ── PAN ──────────► token-service ── token ─────────► téléphone
Banque (C) ── token ────────► token-service ── cryptogramme ──► téléphone (QR)
Terminal (A) ── token + cryptogramme ──► switch (B) ──► token-service ── PAN ──► switch ──► banque
```

Service : `http://token-service` (Eureka), port 8084. Routes **internes** : ne jamais les exposer par la Gateway.
Elles n'ont pas d'authentification propre.

| Route | Appelée par | Rôle |
|---|---|---|
| `POST /api/v1/tokens` | C | PAN → token |
| `POST /api/v1/tokens/{token}/cryptograms` | C | Cryptogramme pour un nouveau QR |
| `POST /api/v1/detokenizations` | B | Token + cryptogramme → PAN |
| `GET /api/v1/cryptogram-attempts/{transactionId}` | Équipe | Expliquer un refus : par qui et quand |

## Pour C (portefeuille)

```
POST /api/v1/tokens
{ "pan": "<16 chiffres>", "expiryMonth": 9, "expiryYear": 2028 }
→ 201 { "token": "tok_…", "maskedPan": "400000******7899", "expiryMonth": 9, "expiryYear": 2028 }

POST /api/v1/tokens/tok_…/cryptograms        (sans corps)
→ 201 { "token": "tok_…", "cryptogram": "…", "expiresAt": "2026-12-26T10:02:00Z" }
```

C ne garde que l'empreinte du PAN : le token est donc demandé **quand le client recopie sa carte** dans l'application
(CFL-55), et le numéro n'est pas conservé. C vérifie que la carte appartient bien au client connecté avant de demander un cryptogramme.

## Pour A (terminal)

Le terminal envoie le contenu du QR au switch, sans carte (contrat `acquirer-to-switch.yaml`) :
`channel = MOBILE_WALLET` et `wallet = { token, cryptogram }`. Chaque nouveau paiement a besoin d'un nouveau QR.

## Contrôle du cryptogramme

| Résultat | Cas | Réponse à A |
|---|---|---|
| `ACCEPTE` | Première utilisation, ou même paiement renvoyé (même `transactionId`, commerçant et terminal) | Décision de la banque |
| `REJEU` | Déjà utilisé par un autre paiement | `REFUSEE` / `SUSPICION_FRAUDE` |
| `EXPIRE` | Plus de 2 minutes | `REFUSEE` / `SUSPICION_FRAUDE` |
| `INCONNU` | Jamais émis, ou émis pour un autre token | `REFUSEE` / `SUSPICION_FRAUDE` |

`token-service` injoignable : 503. Rien n'est journalisé, le même paiement peut être renvoyé.

Un rejeu s'explique ainsi :

```json
[{ "result": "REJEU",
   "presentedBy": { "transactionId": "…", "merchantId": "M-0666", "terminalId": "TPE-99", "at": "2026-12-26T10:01:12Z" },
   "firstUse":    { "transactionId": "…", "merchantId": "M-0001", "terminalId": "TPE-01", "at": "2026-12-26T10:00:41Z" } }]
```

## Sécurité

- Le PAN est chiffré en base (AES-256-GCM). Le cryptogramme n'est gardé que sous forme d'empreinte.
- La clé `TOKEN_ENCRYPTION_KEY` (`openssl rand -base64 32`) est **obligatoire** : sans elle, le service ne démarre pas.
  Si elle est perdue ou changée, les tokens existants deviennent inutilisables.
