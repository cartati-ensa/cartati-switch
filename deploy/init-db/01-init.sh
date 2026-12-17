#!/bin/bash
# Premier démarrage de switch-db uniquement : une base et un rôle par service (règle « une base par service »).
set -e
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
    --set=switch_password="$DB_PASSWORD_SWITCH" \
    --set=token_password="$DB_PASSWORD_TOKEN" <<'SQL'
SELECT format('CREATE ROLE switch LOGIN PASSWORD %L', :'switch_password') \gexec
CREATE DATABASE cartati_switch OWNER switch;
SELECT format('CREATE ROLE token LOGIN PASSWORD %L', :'token_password') \gexec
CREATE DATABASE cartati_token OWNER token;
SQL
echo "Bases cartati_switch et cartati_token créées."
