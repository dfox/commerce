#!/usr/bin/env bash
# Clears what the application keeps on Kafka and OpenSearch, for a fresh start: every topic and
# consumer group named "commerce.", which includes Kafka Streams' own, and the product search's
# index, and Prometheus' data. A server never does this itself, since a node that did as it started would delete the
# topics from under the others. Other topics, groups and indexes are left alone. The search
# goes too, since a rebuild only writes products, so one kept would still find those from before. The containers and their volumes are kept, so the
# next ./start.sh makes the topics again and seeds the fixtures. Run `docker compose down -v`
# instead to delete Kafka's data.
set -euo pipefail

cd "$(dirname "$0")"
source scripts/compose.sh

# Clearing isn't one step, and a running server would write to the topics meanwhile, leaving its
# Kafka Streams stores disagreeing with them
if [ "$(curl -s -o /dev/null -w '%{http_code}' --max-time 3 http://localhost:8080/products || true)" != "000" ]; then
  echo "A server is running on localhost:8080. Stop it before resetting." >&2
  exit 1
fi

compose up -d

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

kafka() {
  local tool=$1
  shift
  compose exec -T kafka "/opt/kafka/bin/$tool" --bootstrap-server localhost:9092 "$@"
}

# Names never have spaces, so a word list does, where mapfile would need a newer bash than a Mac has
topics=$(kafka kafka-topics.sh --list | grep '^commerce\.' || true)
for topic in $topics; do
  echo "Deleting topic $topic"
  kafka kafka-topics.sh --delete --topic "$topic"
done

groups=$(kafka kafka-consumer-groups.sh --list | grep '^commerce\.' || true)
for group in $groups; do
  echo "Deleting consumer group $group"
  kafka kafka-consumer-groups.sh --delete --group "$group"
done

echo "Deleting the OpenSearch index commerce-products"
compose exec -T opensearch curl -s -o /dev/null -X DELETE localhost:9200/commerce-products

# Prometheus' history is of the shop that's been cleared, so its volume goes too. A volume in use
# can't be deleted, so its container goes first, and comes back if it was running. Compose names
# the volume after this directory, as it does the project.
prometheus=$(compose --profile telemetry ps -q prometheus)
compose --profile telemetry rm -s -f prometheus > /dev/null
echo "Deleting Prometheus' data"
docker volume rm -f "$(basename "$PWD" | tr '[:upper:]' '[:lower:]')_prometheus-data" > /dev/null
if [ -n "$prometheus" ]; then
  compose --profile telemetry up -d prometheus
fi

echo "Reset done"
