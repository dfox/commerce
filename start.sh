#!/usr/bin/env bash
# Runs the application with its topics on Kafka and the repositories' store on Redis: starts both
# from compose.yaml, waits until they answer, and then runs the server. The topics are where
# everything is saved, and Redis keeps a copy of them, so a restart carries on from where the last
# run left off without reading the topics again. Pass COMMERCE_KAFKA_RESET=true to start afresh,
# which clears Redis too, or run `docker compose down -v` to delete both servers' data.
set -euo pipefail

cd "$(dirname "$0")"

docker compose up -d

# A container is up before the server inside it can take connections
wait_for() {
  local name=$1
  shift
  echo "Waiting for $name…"
  for _ in $(seq 1 60); do
    if docker compose exec -T "$@" > /dev/null 2>&1; then
      return 0
    fi
    sleep 1
  done
  echo "$name didn't answer within a minute. See: docker compose logs" >&2
  exit 1
}

wait_for "Kafka on localhost:9092" kafka /opt/kafka/bin/kafka-broker-api-versions.sh --bootstrap-server localhost:9092
wait_for "Redis on localhost:6379" redis redis-cli ping

exec env KAFKA_BOOTSTRAP_SERVERS=localhost:9092 REDIS_URL=redis://localhost:6379 ./gradlew run
