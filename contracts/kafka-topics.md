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
| `cartati.notifications` | à définir | à définir | `transactionId` | À définir par la première équipe qui l'utilise | 7 jours | 1 Mio |

- Chaque topic a 1 partition : les messages sont lus dans l'ordre d'envoi.
- Les topics sont créés par `kafka/create-topics.sh`. La création automatique est désactivée : une faute de
  frappe dans un nom donne une erreur au lieu d'un nouveau topic.
- Nom d'un nouveau topic : `cartati.<sujet>`, à ajouter dans le script **et** dans ce tableau.
- Groupe de consommateurs : le nom du service (ex. `issuer-service`).
- Un message peut être reçu deux fois : le consommateur ignore un `fileId` déjà traité.
- Aucun PAN complet, CVV ou OTP dans un message.

Pour envoyer un fichier de plus de 1 Mio, le producteur doit aussi régler `max.request.size` à `5242880`.

## 3. Adresses

| Depuis | `bootstrap-servers` |
|---|---|
| Un service lancé avec Maven sur le PC | `localhost:9092` |
| Un conteneur (local ou VM) | `kafka:19092` |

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
