#!/usr/bin/env bash
# Runs the application with its topics on Kafka: starts the broker from compose.yaml, waits until
# it answers, and then runs the server. Pass COMMERCE_KAFKA_RESET=false to keep the topics from
# the last run. `docker compose down` stops the broker and forgets everything on it.
set -euo pipefail

cd "$(dirname "$0")"

docker compose up -d

# The container is up before the broker inside it can take connections
echo "Waiting for Kafka on localhost:9092…"
for _ in $(seq 1 60); do
  if docker compose exec -T kafka /opt/kafka/bin/kafka-broker-api-versions.sh --bootstrap-server localhost:9092 > /dev/null 2>&1; then
    exec env KAFKA_BOOTSTRAP_SERVERS=localhost:9092 ./gradlew run
  fi
  sleep 1
done

echo "Kafka didn't answer on localhost:9092 within a minute. See: docker compose logs kafka" >&2
exit 1
