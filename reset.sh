#!/usr/bin/env bash
# Clears what the application keeps on Kafka, OpenSearch and SeaweedFS, for a fresh start: every
# topic and consumer group named "commerce.", which includes Kafka Streams' own, the product
# search's index, the index of records, the photos' bucket, and Prometheus' data. A server never
# does this itself, since a node that did as it started would delete the topics from under the
# others. Other topics, groups and indexes are left alone. The indexes go too, since a rebuild only
# writes, so one kept would still find what was there before. The containers and their volumes are
# kept, so the next ./start.sh makes the topics again and seeds the fixtures. Run
# `docker compose down -v` instead to delete Kafka's data.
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
# Inside the container localhost is IPv6 first, and SeaweedFS listens only on IPv4
wait_for "SeaweedFS on localhost:8333" seaweedfs nc -z 127.0.0.1 8333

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

# Every index the search and the records have had, so one from before a change of its shape goes too
echo "Deleting the OpenSearch indexes commerce-products* and commerce-records*"
compose exec -T opensearch curl -s -o /dev/null -X DELETE "localhost:9200/commerce-products*,commerce-records*"

# The photos belong to products that are being cleared, and seeding makes new ones
echo "Deleting the photos' bucket commerce-photos"
# There's no bucket until the first photo is saved, which weed shell reports as a failure
echo "s3.bucket.delete -name commerce-photos" | compose exec -T seaweedfs weed shell > /dev/null 2>&1 || echo "There was no bucket"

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
