# Format du fichier de compensation (CFL-24)

> Propriétaire : **équipe B (switch)**. Producteur : `switch-service` (CFL-61). Consommateur : `issuer-service`, batch de réconciliation (CFL-62).
> Toute modification = PR relue par B **et** C.
> Version du format : **1.0**

## 1. À quoi sert ce fichier

Pendant la journée, le switch voit passer toutes les captures et tous les remboursements.
Chaque soir, il envoie à la banque émettrice (C) **la liste des mouvements à régler**.
C compare cette liste à ses propres enregistrements (réconciliation) et signale les écarts :
transaction présente d'un seul côté, montant différent, statut différent.

## 2. Décisions

| Sujet | Décision | Statut |
|---|---|---|
| Format | **Fichier CSV** (texte, lisible, facile à comparer) | Retenu (CFL-24) |
| Transport | **Kafka** (choix de l'équipe), topic **`cartati.settlement`** : un message par fichier, clé = `issuerId`, valeur = le contenu CSV complet. Kafka conserve les messages, donc C peut relire un fichier si sa réconciliation échoue. En attendant Kafka sur l'environnement commun (CFL-30), le fichier est déposé dans un dossier partagé. | Retenu (CFL-24), mis en service avec Kafka (CFL-30) |
| Un fichier par | émetteur (`issuerId`) et par journée | Retenu (CFL-24) |
| Heure de génération | **00:05 UTC**, pour la journée **précédente** (de 00:00:00 à 23:59:59 UTC). On attend la fin de la journée pour n'oublier aucun mouvement. Ex. : le fichier du 14/12 est généré le 15/12 à 00:05 UTC. | Retenu (CFL-24) |

## 3. Nom du fichier

```
CARTATI_SETTLEMENT_<issuerId>_<AAAAMMJJ>_<seq>.csv
```

- `issuerId` : identifiant de l'émetteur, tel qu'utilisé dans la table de routage BIN (ex. `issuer-service`)
- `AAAAMMJJ` : journée de compensation (UTC)
- `seq` : numéro sur 3 chiffres (`001`). On ne l'incrémente que si le fichier est **renvoyé corrigé** : C garde le plus grand.
  Chaque nuit, le switch revérifie les 7 derniers jours : un mouvement enregistré après l'envoi (ex. capture
  relancée après minuit, avec la date de la veille) donne un fichier `002` **complet** pour sa journée.

Exemple : `CARTATI_SETTLEMENT_issuer-service_20261214_001.csv`

## 4. Règles générales

- Encodage **UTF-8**, séparateur **`;`**, fin de ligne `\n`, **pas** de guillemets (aucun champ ne contient `;`).
- **Montants** : entiers en **centimes**, toujours positifs (`12550` = 125,50 MAD). Jamais de virgule ni de `double`.
- **Dates** : ISO 8601 en UTC (`2026-12-14T10:15:30Z`).
- **Données sensibles** : seulement le `maskedPan` (6 premiers + 4 derniers chiffres). Jamais le PAN complet, le CVV ou l'OTP.
- Le fichier contient **3 types de lignes**, indiqués par la 1re colonne :
  `H` (en-tête, 1 ligne), `D` (détail, 0 à n lignes), `T` (fin, 1 ligne).
- Un fichier **sans mouvement** est quand même envoyé (lignes `H` et `T`, `recordCount = 0`) : C sait ainsi que la journée est vide, et non que le fichier est perdu.

## 5. Quels mouvements entrent dans le fichier

Une ligne `D` par **mouvement d'argent** de la journée :

| Mouvement | Quand | Montant |
|---|---|---|
| `CAPTURE` | La transaction est passée `CAPTUREE` dans la journée | Montant capturé |
| `REFUND` | Un remboursement a été **accepté** dans la journée | Montant de ce remboursement |

**N'entrent pas** dans le fichier : transactions `EN_ATTENTE`, `AUTORISEE` (non capturées), `REFUSEE`, `ANNULEE`, remboursements refusés.

Un remboursement apparaît le jour où il a lieu, même si la capture date d'un autre jour.
Une transaction peut donc avoir une ligne `CAPTURE` un jour et une ou plusieurs lignes `REFUND` les jours suivants (ou le même jour).

## 6. Description des lignes

### Ligne `H`, en-tête

| # | Champ | Type | Exemple | Description |
|---|---|---|---|---|
| 1 | `recordType` | `H` | `H` | |
| 2 | `formatVersion` | texte | `1.0` | Version de ce document |
| 3 | `issuerId` | texte | `issuer-service` | Destinataire |
| 4 | `settlementDate` | date `AAAA-MM-JJ` | `2026-12-14` | Journée compensée (UTC) |
| 5 | `generatedAt` | date-heure UTC | `2026-12-15T00:05:00Z` | Heure de génération (le lendemain de `settlementDate`) |
| 6 | `fileId` | UUID | `0c9e...` | Identifiant unique du fichier, pour qu'un fichier reçu deux fois ne soit traité qu'une fois |

### Ligne `D`, détail (un mouvement)

| # | Champ | Type | Obligatoire | Exemple | Description |
|---|---|---|---|---|---|
| 1 | `recordType` | `D` | oui | `D` | |
| 2 | `lineNumber` | entier | oui | `1` | Numéro de la ligne de détail, à partir de 1 |
| 3 | `movementType` | `CAPTURE` / `REFUND` | oui | `CAPTURE` | Voir section 5 |
| 4 | `transactionId` | UUID | oui | `3f6c1a52-...` | Généré par A, identique de bout en bout. **Clé de réconciliation** |
| 5 | `refundId` | UUID | si `REFUND` | `9b8a7c6d-...` | Vide pour `CAPTURE` |
| 6 | `authorizationCode` | 6 caractères | oui, sauf exception | `A1B2C3` | Code renvoyé par C à l'autorisation. **Vide** si le switch n'a jamais reçu cette réponse : la ligne reste valable, C rapproche par `transactionId` |
| 7 | `bin` | 6 chiffres | oui | `497010` | Utilisé pour le routage |
| 8 | `maskedPan` | texte | oui | `497010******7890` | |
| 9 | `merchantId` | texte | oui | `M-0001` | Commerçant |
| 10 | `terminalId` | texte | oui | `WEB-01` | |
| 11 | `amount` | entier (centimes) | oui | `12550` | Montant du mouvement, toujours > 0 |
| 12 | `currency` | ISO 4217 | oui | `MAD` | |
| 13 | `transactionStatus` | statut CFL-23 | oui | `CAPTUREE` | Statut de la transaction **après** ce mouvement (`CAPTUREE` ou `REMBOURSEE`) |
| 14 | `authorizedAt` | date-heure UTC | oui | `2026-12-14T10:15:31Z` | Date de l'autorisation. Si le switch n'a jamais reçu la réponse : date de réception de la demande |
| 15 | `movementAt` | date-heure UTC | oui | `2026-12-14T18:02:10Z` | Date de la capture ou du remboursement |

### Ligne `T`, fin (contrôle)

| # | Champ | Type | Exemple | Description |
|---|---|---|---|---|
| 1 | `recordType` | `T` | `T` | |
| 2 | `recordCount` | entier | `4` | Nombre de lignes `D` |
| 3 | `captureCount` | entier | `3` | Nombre de lignes `CAPTURE` |
| 4 | `captureTotal` | entier (centimes) | `27050` | Somme des montants `CAPTURE` |
| 5 | `refundCount` | entier | `1` | Nombre de lignes `REFUND` |
| 6 | `refundTotal` | entier (centimes) | `5000` | Somme des montants `REFUND` |
| 7 | `netTotal` | entier (centimes) | `22050` | `captureTotal - refundTotal` (peut être négatif) |

La ligne `T` permet à C de vérifier **avant** la réconciliation que le fichier est complet :
si le nombre de lignes ou les totaux ne correspondent pas, le fichier est **rejeté en entier** (fichier tronqué ou corrompu).

## 7. Contrôles côté émetteur (C, CFL-62)

1. Le fichier a exactement une ligne `H` en premier et une ligne `T` en dernier.
2. `recordCount`, les compteurs et les totaux de `T` correspondent aux lignes `D`.
3. Un `fileId` déjà traité est ignoré (idempotence).
4. Pour chaque ligne `D`, C cherche le mouvement par `transactionId` (+ `refundId` pour un remboursement) et compare montant et statut.
5. Écarts à signaler :
   - `MISSING_AT_ISSUER` : présent dans le fichier, inconnu chez C
   - `MISSING_IN_FILE` : capturé ou remboursé chez C ce jour-là, absent du fichier
   - `AMOUNT_MISMATCH` : même mouvement, montants différents
   - `STATUS_MISMATCH` : même mouvement, statuts différents

## 8. Exemple

Fichier complet : [`examples/CARTATI_SETTLEMENT_issuer-service_20261214_001.csv`](examples/CARTATI_SETTLEMENT_issuer-service_20261214_001.csv)

Il contient 3 captures et 1 remboursement partiel (50,00 MAD sur la transaction de 125,50 MAD).
