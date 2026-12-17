#!/usr/bin/env bash
# Déploie une équipe CARTATI sur la VM (appelé par Jenkins à chaque build de main, ou à la main).
#   bash deploy/deploy.sh <equipe> <tag>        ex. : bash deploy/deploy.sh acquirer b9-1a2b3c4
#
# - Les fichiers de déploiement sont copiés dans /opt/cartati/<equipe>/ : Jenkins parle au Docker de l'hôte,
#   donc les chemins montés (init-db) doivent exister sur l'hôte, pas seulement dans le conteneur Jenkins.
# - Les secrets restent dans /opt/cartati/<equipe>/.env (chmod 600), jamais dans le dépôt.
# - Sans ce .env, rien n'est déployé (le build reste vert) : la VM n'est pas encore préparée.
set -euo pipefail

TEAM="${1:?usage : deploy.sh <equipe> <tag>}"
TAG="${2:?usage : deploy.sh <equipe> <tag>}"
DIR="/opt/cartati/$TEAM"
SRC="$(cd "$(dirname "$0")" && pwd)"
REGISTRY_HOST="${REGISTRY:-ghcr.io}"

if [ ! -f "$DIR/.env" ]; then
  echo "Déploiement ignoré : $DIR/.env absent (voir deploy/README.md)."
  exit 0
fi
if ! docker compose version >/dev/null 2>&1; then
  echo "ERREUR : « docker compose » absent dans le conteneur Jenkins (installer le paquet docker-compose-plugin)." >&2
  exit 1
fi

# 1. Fichiers de déploiement à jour sur l'hôte (le .env n'est jamais touché)
install -d -m 755 "$DIR"
install -m 644 "$SRC/docker-compose.yml" "$DIR/docker-compose.yml"
if [ -d "$SRC/init-db" ]; then
  rm -rf "$DIR/init-db" && cp -r "$SRC/init-db" "$DIR/init-db" && chmod -R a+rX "$DIR/init-db"
fi

# 2. Réseau partagé entre acquéreur, switch et émetteur
docker network inspect cartati-net >/dev/null 2>&1 || docker network create cartati-net

# 3. Connexion au registre (identifiants fournis par Jenkins : U / P), déconnexion garantie
if [ -n "${U:-}" ] && [ -n "${P:-}" ]; then
  echo "$P" | docker login "$REGISTRY_HOST" -u "$U" --password-stdin >/dev/null
  trap 'docker logout "$REGISTRY_HOST" >/dev/null 2>&1 || true' EXIT
fi

# 4. Images du tag demandé, puis redémarrage des seuls conteneurs qui changent
cd "$DIR"
export IMAGE_TAG="$TAG"
docker compose --env-file .env pull --quiet
docker compose --env-file .env up -d --remove-orphans
echo "$TAG" > "$DIR/DEPLOYED_TAG"
docker compose --env-file .env ps
echo "Déployé : $TEAM $TAG"
