#!/bin/bash
# CFL-30 : crée les topics CARTATI. Peut être relancé sans risque (--if-not-exists).
# Noms, clés et rétention : contracts/kafka-topics.md
set -euo pipefail

BOOTSTRAP="${KAFKA_BOOTSTRAP_SERVERS:-kafka:19092}"

creer() {   # $1 = topic, $2 = rétention en jours, $3 = taille max d'un message en octets
  /opt/kafka/bin/kafka-topics.sh --bootstrap-server "$BOOTSTRAP" --create --if-not-exists \
    --topic "$1" --partitions 1 --replication-factor 1 \
    --config "retention.ms=$(( $2 * 24 * 60 * 60 * 1000 ))" \
    --config "max.message.bytes=$3"
}

creer cartati.settlement    30 5242880
creer cartati.notifications  7 1048576

/opt/kafka/bin/kafka-topics.sh --bootstrap-server "$BOOTSTRAP" --describe
