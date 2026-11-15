#!/usr/bin/env bash
# Clears what the application keeps on Kafka, Redis and OpenSearch, for a fresh start: every topic
# and consumer group named "commerce.", every Redis key named "commerce:", and the product search's
# index. A server never does this itself, since a node that did as it started would delete the
# topics from under the others. Other topics, groups, keys and indexes are left alone. The search
# goes too, since a rebuild only writes products, so one kept would still find those from before. The containers and their volumes are kept, so the
# next ./start.sh makes the topics again and seeds the fixtures. Run `docker compose down -v`
# instead to delete both servers' data.
set -euo pipefail

cd "$(dirname "$0")"
source scripts/compose.sh

# Clearing isn't one step, and a running server would write to the topics and Redis meanwhile,
# leaving a copy that disagrees with its topics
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
wait_for "Redis on localhost:6379" redis redis-cli ping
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

echo "Deleting Redis keys under commerce:"
compose exec -T redis sh -c "redis-cli --scan --pattern 'commerce:*' --count 1000 | xargs -r redis-cli unlink > /dev/null"

echo "Deleting the OpenSearch index commerce-products"
compose exec -T opensearch curl -s -o /dev/null -X DELETE localhost:9200/commerce-products

echo "Reset done"
