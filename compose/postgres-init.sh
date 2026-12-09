#!/bin/sh
# Une base et un rôle par service, comme le ConfigMap postgres-init de k8s/postgres.yaml.
# Exécuté une seule fois par l'image postgres, quand son volume de données est vide.
set -e
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres \
     -v cars_password="$CARS_DB_PASSWORD" \
     -v reservations_password="$RESERVATIONS_DB_PASSWORD" <<'SQL'
CREATE ROLE cars LOGIN PASSWORD :'cars_password';
CREATE DATABASE cars OWNER cars;
REVOKE ALL ON DATABASE cars FROM PUBLIC;

CREATE ROLE reservations LOGIN PASSWORD :'reservations_password';
CREATE DATABASE reservations OWNER reservations;
REVOKE ALL ON DATABASE reservations FROM PUBLIC;
SQL
