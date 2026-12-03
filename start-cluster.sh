#!/usr/bin/env bash
# Runs the application as a cluster of three servers on Kafka, OpenSearch and SeaweedFS: starts them,
# and Keycloak, from compose.yaml, builds the application, starts a server on each of ports 8081 to 8083, and puts a
# balancer in front of them on port 8080. Kafka shares the topics' partitions out between the
# servers, for Kafka Streams and for each consumer group (see docs/operating/cluster.md). Their logs are in
# build/cluster. Ctrl-C, or TERM, stops the servers and the balancer, and leaves the rest running.
# COMMERCE_INSTALL runs an install that's already built, rather than building this one, and
# COMMERCE_NODE_OPTS adds JVM options to each server's, which is how ./bench.sh runs its settings.
# With --telemetry, it also starts Prometheus and Grafana, which shows the servers' metrics on
# http://localhost:3000, and leaves them running when the cluster stops, to look back over. The
# servers share COMMERCE_SESSION_KEY, which seals shoppers' sessions, so any of them opens one that
# another made. A key is made for this run if it isn't set.
set -euo pipefail

cd "$(dirname "$0")"
source scripts/compose.sh
source scripts/telemetry.sh "$@"

NODES=(8081 8082 8083)

compose up -d kafka opensearch seaweedfs keycloak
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

# One build that every server runs, rather than three Gradle runs at once
if [ -z "${COMMERCE_INSTALL:-}" ]; then
  ./gradlew :commerce-app:installDist
fi
install=${COMMERCE_INSTALL:-commerce-app/build/install/commerce-app}

# One key for every server, made once
: "${COMMERCE_SESSION_KEY:=$(openssl rand -base64 32)}"

mkdir -p build/cluster
pids=()
stop() {
  echo "Stopping the cluster…"
  kill "${pids[@]}" 2> /dev/null || true
  wait "${pids[@]}" 2> /dev/null || true
  compose --profile cluster stop balancer
}
trap stop EXIT
# So stopping it the way a script would, rather than with Ctrl-C, still stops the servers
trap 'exit 143' TERM

for port in "${NODES[@]}"; do
  # The JVM gives each server a GC thread for every core, so three on one machine would have three
  # times as many as it has cores, all wanting one at once when they collect
  KAFKA_BOOTSTRAP_SERVERS=localhost:9092 OPENSEARCH_URL=http://localhost:9200 \
    S3_URL=http://localhost:8333 S3_ACCESS_KEY=commerce S3_SECRET_KEY=commerce-secret \
    COMMERCE_GENERATED_IMAGES="$PWD/generated-images" COMMERCE_SESSION_KEY="$COMMERCE_SESSION_KEY" \
    KEYCLOAK_URL=http://localhost:8180/realms/commerce KEYCLOAK_CLIENT_SECRET=commerce-client-secret \
    COMMERCE_URL=http://localhost:8080 \
    COMMERCE_PORT=$port COMMERCE_APP_OPTS="-XX:ParallelGCThreads=2 -XX:ConcGCThreads=1 ${COMMERCE_NODE_OPTS:-}" \
    "$install/bin/commerce-app" > "build/cluster/node-$port.log" 2>&1 &
  pids+=($!)
  echo "Server on localhost:$port, logging to build/cluster/node-$port.log"
done

compose --profile cluster up -d balancer
echo "The shop is on http://localhost:8080 and the admin page on http://localhost:8080/admin. Ctrl-C stops them."

# Whether every server is still running. A server that has stopped stays a zombie until it's waited
# for, so kill -0 would still find it, and `wait -n` needs a newer bash than a Mac has.
running() {
  local pid
  for pid in "${pids[@]}"; do
    case "$(ps -o stat= -p "$pid" | tr -d ' ')" in
      "" | Z*) return 1 ;;
    esac
  done
}

# Stops the rest when any server stops, so a server that fails to start isn't missed
while running; do
  sleep 1
done
echo "A server stopped. See build/cluster for its log." >&2
