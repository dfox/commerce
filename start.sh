#!/usr/bin/env bash
# Runs the application with its topics on Kafka, the product search on OpenSearch and the photos on
# SeaweedFS: starts them, and Keycloak, which admins sign in to, from compose.yaml, waits until
# they answer, and then runs the server. The topics are where
# everything is saved, so a restart carries on from where the last run left off, with Kafka Streams
# rebuilding its stores from their changelogs. Run ./reset.sh first to start afresh, or
# `docker compose down -v` to delete Kafka's data. With --telemetry, it also starts Prometheus and
# Grafana, which shows the server's metrics on http://localhost:3000. Shoppers' sessions are sealed
# with COMMERCE_SESSION_KEY, and a key is made for this run if it isn't set, so set it to keep
# sessions across restarts.
set -euo pipefail

cd "$(dirname "$0")"
source scripts/compose.sh
source scripts/telemetry.sh "$@"

compose up -d
start_telemetry

# A container is up before the server inside it can take connections
wait_for() {
  local name=$1
  shift
  echo "Waiting for ${name}…"
  # OpenSearch can take a minute or more to start
  for _ in $(seq 1 120); do
    if compose exec -T "$@" > /dev/null 2>&1; then
      return 0
    fi
    sleep 1
  done
  echo "$name didn't answer within two minutes. See: $COMPOSE logs" >&2
  exit 1
}

wait_for "Kafka on localhost:9092" kafka /opt/kafka/bin/kafka-broker-api-versions.sh --bootstrap-server localhost:9092
wait_for "OpenSearch on localhost:9200" opensearch curl -sf localhost:9200/_cluster/health
# Inside the container localhost is IPv6 first, and SeaweedFS listens only on IPv4
wait_for "SeaweedFS on localhost:8333" seaweedfs nc -z 127.0.0.1 8333
# Keycloak's image has no curl, so bash asks for the realm, which is there once it's imported
wait_for "Keycloak on localhost:8180" keycloak bash -c \
  'exec 3<>/dev/tcp/127.0.0.1/8080 && printf "GET /realms/commerce HTTP/1.0\r\n\r\n" >&3 && head -1 <&3 | grep -q " 200 "'

# 32 random bytes, which is as many as the server needs
: "${COMMERCE_SESSION_KEY:=$(openssl rand -base64 32)}"

exec env KAFKA_BOOTSTRAP_SERVERS=localhost:9092 OPENSEARCH_URL=http://localhost:9200 \
  S3_URL=http://localhost:8333 S3_ACCESS_KEY=commerce S3_SECRET_KEY=commerce-secret \
  COMMERCE_GENERATED_IMAGES="$PWD/generated-images" COMMERCE_SESSION_KEY="$COMMERCE_SESSION_KEY" \
  KEYCLOAK_URL=http://localhost:8180/realms/commerce KEYCLOAK_CLIENT_SECRET=commerce-client-secret \
  COMMERCE_URL="http://localhost:${COMMERCE_PORT:-8080}" \
  ./gradlew :commerce-app:run
