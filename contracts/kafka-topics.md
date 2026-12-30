# Kafka : broker et topics (CFL-30)

> Propriétaire : **équipe B (switch)**. Changer un nom, une clé ou un format = PR relue par les équipes concernées.

## 1. Choix

**Apache Kafka 3.9.1**, un seul broker en mode **KRaft** (sans Zookeeper).
Kafka conserve les messages après lecture : l'émetteur peut relire un fichier de compensation si sa
réconciliation échoue. Un seul broker suffit pour le projet, mais il n'y a pas de réplication.

## 2. Topics

| Topic | Producteur | Consommateur | Clé | Valeur | Rétention | Taille max |
|---|---|---|---|---|---|---|
| `cartati.settlement` | `switch-service` (CFL-61) | `issuer-service` (CFL-62) | `issuerId` | Fichier CSV complet, UTF-8 ([format](settlement-file-format.md)) : 1 message = 1 fichier | 30 jours | 5 Mio |
| `cartati.notifications` | `switch-service` | `issuer-service` | `transactionId` | JSON : 1 message = 1 événement (voir plus bas) | 7 jours | 1 Mio |

- Chaque topic a 1 partition : les messages sont lus dans l'ordre d'envoi.
- Les topics sont créés par `kafka/create-topics.sh`. La création automatique est désactivée : une faute de
  frappe dans un nom donne une erreur au lieu d'un nouveau topic.
- Nom d'un nouveau topic : `cartati.<sujet>`, à ajouter dans le script **et** dans ce tableau.
- Groupe de consommateurs : le nom du service (ex. `issuer-service`).
- Un message peut être reçu deux fois : le consommateur ignore un `fileId` déjà traité.
- Aucun PAN complet, CVV ou OTP dans un message.

Pour envoyer un fichier de plus de 1 Mio, le producteur doit aussi régler `max.request.size` à `5242880`.

### Fichier de compensation (CFL-61)

- Envoyé chaque nuit à **00:05 UTC** pour la veille, un message par émetteur, même sans mouvement.
- En-tête Kafka **`fileName`** : le nom du fichier, avec son numéro (`..._001.csv`).
- Renvoi sans changement : même contenu et même `fileId`. Si les mouvements ont changé : nouveau `fileId` et
  numéro suivant ; C garde le plus grand numéro de la journée.
- Lancer à la main, depuis le réseau interne (la Gateway n'expose pas cette route) :
  `POST http://switch-service:8083/api/v1/admin/settlements?date=2026-12-14` (sans `date` : la veille).
  Réponse 503 si un fichier n'est pas parti : il est conservé et repris la nuit suivante, ou en relançant.
- Chaque nuit, les 6 journées avant la veille sont revérifiées : seuls les fichiers corrigés (numéro suivant) ou
  jamais envoyés partent.
- La journée en cours est acceptée pour la démo. Le fichier est alors partiel ; celui de la nuit le remplace.

### Notifications du porteur

Le switch annonce à la banque ce que le porteur doit apprendre ; elle l'affiche dans son application.

```json
{ "eventId": "3f6c…:AUTORISEE", "type": "AUTORISEE", "transactionId": "3f6c…", "declineCode": null,
  "amount": 12550, "currency": "MAD", "occurredAt": "2026-12-30T10:15:31Z" }
```

- `type` : `AUTORISEE`, `REFUSEE`, `ANNULEE` ou `REMBOURSEMENT`. `amount` est en centimes ; pour un remboursement,
  c'est le montant de **ce** remboursement.
- `eventId` est unique : C ignore un événement déjà reçu.
- Aucune donnée de carte : C retrouve la carte et le client avec `transactionId`. Une transaction qu'elle ne connaît
  pas (refus de l'anti-fraude avant l'appel à la banque) est ignorée.
- Groupe de consommateurs : `issuer-service-notifications`, séparé de la compensation.
- L'envoi se fait après l'enregistrement du paiement et sur un autre thread : Kafka arrêté, les paiements continuent
  et seules les notifications sont perdues. La compensation, elle, est toujours reprise.

## 3. Adresses

| Depuis | `bootstrap-servers` |
|---|---|
| Un service lancé avec Maven sur le PC | `localhost:9092` |
| Un conteneur (local ou VM) | `kafka:19092` |

Le switch lit cette adresse dans la variable `KAFKA_BOOTSTRAP_SERVERS` (par défaut `localhost:9092`).
Sur la VM, elle doit valoir `kafka:19092` dans le service `switch-service` de `/opt/cartati/docker-compose.yml`.

Le port 9092 n'est publié que sur `127.0.0.1` en local. Sur la VM, aucun port n'est publié.

## 4. Essayer en local

```bash
docker compose up -d kafka kafka-init
docker compose logs kafka-init          # affiche les 2 topics
docker compose exec kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list
```

`kafka-init` s'arrête après la création des topics : `Exited (0)` est normal.

## 5. Mettre en service sur la VM

Kafka a son propre projet Compose : `/opt/cartati/docker-compose.yml` et `deploy.sh` ne changent pas.
Prévenir l'équipe avant, et vérifier qu'il reste au moins 1 Go « available » avec `free -h`.

```bash
# 1. Copier docker-compose.vm.yml et create-topics.sh (dossier kafka/) dans /opt/cartati/kafka

# 2. Trouver le réseau Docker des services CARTATI
docker inspect cartati-switch --format '{{range $k, $v := .NetworkSettings.Networks}}{{$k}}{{"\n"}}{{end}}'

# 3. Démarrer, en remplaçant <réseau> par le nom affiché
cd /opt/cartati/kafka
echo "CARTATI_NETWORK=<réseau>" > .env
docker compose -f docker-compose.vm.yml up -d

# 4. Vérifier : « healthy », puis les 2 topics
docker ps --filter name=cartati-kafka
docker compose -f docker-compose.vm.yml logs kafka-init
```

Arrêter sans perdre les messages : `docker compose -f docker-compose.vm.yml down` (ne pas ajouter `-v`).
