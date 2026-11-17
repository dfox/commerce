# Sourced by the scripts that start servers, with their arguments. Reads --telemetry, the only one
# they take, and defines `start_telemetry`, which starts Prometheus and Grafana if it was given.

TELEMETRY=""
for arg in "$@"; do
  case "$arg" in
    --telemetry) TELEMETRY=1 ;;
    *)
      echo "Unknown option $arg. The only option is --telemetry, which starts Prometheus and Grafana." >&2
      exit 1
      ;;
  esac
done

start_telemetry() {
  if [ -n "$TELEMETRY" ]; then
    compose --profile telemetry up -d prometheus grafana
    echo "Prometheus is on http://localhost:9090 and Grafana on http://localhost:3000"
  fi
}
