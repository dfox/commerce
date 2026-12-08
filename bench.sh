#!/usr/bin/env bash
# Compares settings of the cluster under the same load, in a way that can be repeated:
#
#   ./bench.sh before=HEAD~1 after=HEAD 'gc4=HEAD -XX:ParallelGCThreads=4'
#
# A setting is a name, a git ref, and any JVM options for its servers. Each ref is built once, in a
# worktree of its own under build/bench, and "." builds this checkout as it is, uncommitted changes
# and all. Each ref's own shoppers send it the load, since they speak its API. Then, in rounds, each
# setting resets Kafka, OpenSearch and the photos, starts the cluster, waits for it to settle, warms
# it up with a run that isn't counted, and sends the shoppers with one seed.
# The cluster runs with Prometheus, which is asked afterwards for what the servers saw during the
# run. Every run's report, CPU and server-side figures go in build/bench/<time>, and a table at the
# end has a row for each run. See docs/operating/shoppers.md#comparing-settings.
#
# Options, before the settings:
#   --rounds <n>      How many times to run each setting (default 2)
#   --warmup <args>   The shoppers' options for the warm-up (default: --profile heavy --duration 30s --seed 1)
# Anything after -- goes to the shoppers for the run that counts (default: --profile heavy --duration 2m --seed 2).
#
# It runs its own cluster, so ports 8080 to 8083 must be free, and it deletes what the application
# keeps on Kafka, OpenSearch and SeaweedFS, and Prometheus' data, as ./reset.sh does.
set -euo pipefail

cd "$(dirname "$0")"
root=$(pwd)

rounds=2
warmup="--profile heavy --duration 30s --seed 1"
shopper_args=(--profile heavy --duration 2m --seed 2)
settings=()
while [ $# -gt 0 ]; do
  case "$1" in
    --rounds) rounds=$2; shift 2 ;;
    --warmup) warmup=$2; shift 2 ;;
    --) shift; shopper_args=("$@"); break ;;
    -*) echo "Unknown option: $1" >&2; exit 2 ;;
    *=*) settings+=("$1"); shift ;;
    *) echo "Not a setting: $1. A setting is name=ref, and any JVM options after the ref" >&2; exit 2 ;;
  esac
done
if [ ${#settings[@]} -eq 0 ]; then
  sed -n '2,19p' "$0" | sed 's/^# \{0,1\}//' >&2
  exit 2
fi

# Its servers would answer the shoppers instead, and a reset would delete their data from under them
for port in 8080 8081 8082 8083; do
  if [ "$(curl -s -o /dev/null -w '%{http_code}' --max-time 3 "http://localhost:$port/products" || true)" != "000" ]; then
    echo "Something is listening on localhost:$port. Stop it before benchmarking." >&2
    exit 1
  fi
done

name_of() { echo "${1%%=*}"; }
ref_of() { local rest=${1#*=}; echo "${rest%% *}"; }
opts_of() {
  local rest=${1#*=}
  case "$rest" in
    *" "*) echo "${rest#* }" ;;
    *) echo "" ;;
  esac
}

# Builds a ref once, and says where its installs are. A ref is built by its commit, so two settings
# on the same commit share a build.
mkdir -p build/bench/worktrees
checkout_of() {
  local ref=$1
  if [ "$ref" = "." ]; then
    echo "$root"
    return
  fi
  local commit
  commit=$(git rev-parse --verify --quiet "$ref^{commit}") || { echo "Not a git ref: $ref" >&2; exit 2; }
  echo "$root/build/bench/worktrees/$commit"
}
install_of() { echo "$(checkout_of "$1")/commerce-app/build/install/commerce-app"; }
# Each ref runs its own shoppers, since they follow the API of the build they came with
shoppers_of() { echo "$(checkout_of "$1")/commerce-shoppers/build/install/commerce-shoppers/bin/commerce-shoppers"; }
build() {
  local ref=$1
  if [ "$ref" = "." ]; then
    echo "Building this checkout"
    ./gradlew -q :commerce-app:installDist :commerce-shoppers:installDist
    return
  fi
  local commit dir
  commit=$(git rev-parse --verify "$ref^{commit}")
  dir=build/bench/worktrees/$commit
  if [ ! -d "$dir" ]; then
    git worktree add --detach "$dir" "$commit" > /dev/null
  fi
  echo "Building $ref ($commit) in $dir"
  (cd "$dir" && ./gradlew -q :commerce-app:installDist :commerce-shoppers:installDist)
}

built=" "
for setting in "${settings[@]}"; do
  case "$built" in
    *" $(install_of "$(ref_of "$setting")") "*) continue ;;
  esac
  built="$built$(install_of "$(ref_of "$setting")") "
  build "$(ref_of "$setting")"
  if [ ! -x "$(install_of "$(ref_of "$setting")")/bin/commerce-app" ] || [ ! -x "$(shoppers_of "$(ref_of "$setting")")" ]; then
    echo "Building $(ref_of "$setting") didn't make an install" >&2
    exit 1
  fi
done

out=build/bench/$(date +%Y%m%d-%H%M%S)
mkdir -p "$out"
echo "Writing to $out"

cluster=""
sampler=""
stop_cluster() {
  if [ -n "$sampler" ]; then
    kill "$sampler" 2> /dev/null || true
    wait "$sampler" 2> /dev/null || true
    sampler=""
  fi
  if [ -n "$cluster" ]; then
    kill -TERM "$cluster" 2> /dev/null || true
    wait "$cluster" 2> /dev/null || true
    cluster=""
  fi
}
trap stop_cluster EXIT

# Prometheus' answer to the query $1 at the time $2, as one number, or - if it has none, such as
# for a ref from before the servers had metrics. Every query here gives a single value.
prometheus() {
  curl -s --max-time 10 http://localhost:9090/api/v1/query --data-urlencode "query=$1" --data-urlencode "time=$2" |
    sed -n -E 's/.*"value":\[[^,]*,"([^"]*)"\].*/\1/p' |
    awk '$1 != "NaN" && $1 != "" { v = $1 } END { print (v == "") ? "-" : v }'
}

# $1 rounded to a whole number, since Prometheus works out a count over a window from the samples
# at either end of it, or - for none
whole() { awk -v v="$1" 'BEGIN { if (v == "-") print "-"; else printf "%.0f\n", v }'; }

# $1 in milliseconds, from seconds, or - for none
ms() { awk -v v="$1" 'BEGIN { if (v == "-") print "-"; else printf "%.0f\n", v * 1000 }'; }

# What the servers saw over the run that ended at $1 and lasted $2 seconds. The table's figures go
# in $3/prometheus.env, to be read by summarise, and the rest in $3/prometheus.txt.
ask_prometheus() {
  local at=$1 range="$2s" dir=$3
  local slow="histogram_quantile(0.95, sum by (le) (increase(commerce_saves_seconds_bucket[$range])))"
  {
    echo "save_p95=$(ms "$(prometheus "$slow" "$at")")"
    echo "pay_p95=$(ms "$(prometheus "histogram_quantile(0.95, sum by (le) (increase(commerce_payment_calls_seconds_bucket[$range])))" "$at")")"
    echo "sales_lag=$(prometheus "max_over_time(max(kafka_consumer_fetch_manager_records_lag{client=\"sales-report\"})[$range:5s])" "$at")"
    echo "dead=$(prometheus "max(commerce_dead_letters_waiting)" "$at")"
    echo "gc_max=$(ms "$(prometheus "max_over_time(max(jvm_gc_pause_seconds_max)[$range:5s])" "$at")")"
    echo "cores=$(prometheus "sum(increase(process_cpu_time_ns_total[$range])) / 1e9 / $2" "$at")"
  } > "$dir/prometheus.env"
  {
    echo "Over the run, from Prometheus. Times are in ms."
    echo "stock save p95           $(ms "$(prometheus "histogram_quantile(0.95, sum by (le) (increase(commerce_saves_seconds_bucket{aggregate=\"stock\"}[$range])))" "$at")")"
    echo "save conflicts           $(whole "$(prometheus "sum(increase(commerce_saves_seconds_count{reply=\"Conflict\"}[$range]))" "$at")")"
    echo "longest Streams commit   $(prometheus "max_over_time(max(kafka_stream_thread_commit_latency_max{client=\"aggregates\"})[$range:5s])" "$at")"
    echo "largest backlog          $(prometheus "max_over_time(sum(commerce_consumer_backlog)[$range:5s])" "$at"), the logger's included"
    echo "consumer commits         $(whole "$(prometheus "sum(increase(kafka_consumer_coordinator_commit_total[$range]))" "$at")")"
    echo "rebalances               $(whole "$(prometheus "sum(increase(kafka_consumer_coordinator_rebalance_total[$range]))" "$at")")"
    local node
    for node in 8081 8082 8083; do
      echo "requests on $node        $(whole "$(prometheus "sum(increase(ktor_http_server_requests_seconds_count{node=\"$node\"}[$range]))" "$at")")"
    done
  } > "$dir/prometheus.txt"
}


run() {
  local setting=$1 round=$2
  local name ref opts dir shoppers
  name=$(name_of "$setting")
  ref=$(ref_of "$setting")
  opts=$(opts_of "$setting")
  shoppers=$(shoppers_of "$ref")
  dir=$out/$round-$name
  mkdir -p "$dir"
  echo "Round $round, $name: $ref ${opts}"

  ./reset.sh > "$dir/reset.log" 2>&1
  COMMERCE_INSTALL=$(install_of "$ref") COMMERCE_NODE_OPTS=$opts ./start-cluster.sh --telemetry > "$dir/cluster.log" 2>&1 &
  cluster=$!

  local waited=0
  until [ "$(curl -s -o /dev/null -w '%{http_code}' --max-time 3 http://localhost:8080/products || true)" = "200" ]; do
    sleep 2
    waited=$((waited + 2))
    if [ $waited -ge 300 ]; then
      echo "The cluster didn't answer within five minutes. See $dir/cluster.log and build/cluster" >&2
      exit 1
    fi
  done
  # A cluster that has just started is slow while it seeds (#64 in PLAN.md)
  sleep 45

  # Word splitting is wanted: the warm-up's options are one string
  # shellcheck disable=SC2086
  "$shoppers" --target http://localhost:8080 $warmup > "$dir/warmup.txt" 2>&1 || true

  pmset -g therm > "$dir/therm-before.txt" 2>&1 || true
  # The machine's CPU every 5 seconds. top's first sample covers the time since it started, so
  # it's left out.
  top -l 0 -s 5 -n 0 | grep --line-buffered 'CPU usage' > "$dir/cpu.txt" &
  sampler=$!

  local started ended
  started=$(date +%s)
  "$shoppers" --target http://localhost:8080 "${shopper_args[@]}" > "$dir/report.txt" 2>&1 || true
  ended=$(date +%s)

  kill "$sampler" 2> /dev/null || true
  wait "$sampler" 2> /dev/null || true
  sampler=""
  pmset -g therm > "$dir/therm-after.txt" 2>&1 || true
  # Prometheus scrapes every 5 seconds, so it's given one more before it's asked
  sleep 6
  ask_prometheus "$ended" "$((ended - started))" "$dir"

  stop_cluster
  summarise "$round" "$name" "$dir" | tee -a "$out/summary.txt"
}

# The report's millisecond figure for a route and column, such as p50
route_ms() {
  awk -v route="$2" -v col="$3" '
    index($0, route " ") == 1 {
      rest = substr($0, length(route) + 1); n = split(rest, f, " ")
      # count errors p50 p95 p99 max
      i = (col == "p50") ? 3 : (col == "p95") ? 4 : (col == "p99") ? 5 : 0
      v = f[i]; sub(/ms$/, "", v); print v; exit
    }' "$1"
}

header() {
  printf '%-5s %-12s %8s %6s %6s %6s %9s %9s %9s %8s %8s %7s %9s %5s %6s %6s %5s %5s\n' \
    round setting requests errors p50 p95 start-p50 done-p50 done-p95 save-p95 pay-p95 backlog sales-lag dead gc-max cores busy% therm
}

summarise() {
  local round=$1 name=$2 dir=$3 report=$3/report.txt
  local requests errors backlog busy therm adds save_p95 pay_p95 sales_lag dead gc_max cores
  requests=$(awk '/^all requests /{ print $3; exit }' "$report")
  errors=$(awk '/^all requests /{ print $4; exit }' "$report")
  # The largest backlog the progress lines showed
  backlog=$(awk '{ for (i = 1; i < NF; i++) if ($i == "backlog" && $(i + 1) > m) m = $(i + 1) } END { print m + 0 }' "$report")
  # The servers' figures from Prometheus, among them their CPU, as cores used on average over the run
  # shellcheck disable=SC1091
  source "$dir/prometheus.env"
  [ "$cores" = "-" ] || cores=$(awk -v c="$cores" 'BEGIN { printf "%.2f", c }')
  busy=$(awk 'NR > 1 { for (i = 1; i <= NF; i++) if ($i == "idle") { v = $(i - 1); sub(/%/, "", v); s += 100 - v; n++ } } END { if (n) printf "%.0f", s / n; else print "-" }' "$dir/cpu.txt")
  # pmset says "No ... has been recorded" for each kind of warning when there's been none
  if grep -qv -e '^Note: No ' -e '^$' "$dir/therm-before.txt" "$dir/therm-after.txt"; then therm=warn; else therm=ok; fi
  if grep -q '^The shop adds up' "$report"; then adds=""; else adds="  doesn't add up"; fi
  # Starting a checkout lost the cart's ID from its route when carts came from the session, and a
  # report has only one of the two
  printf '%-5s %-12s %8s %6s %6s %6s %9s %9s %9s %8s %8s %7s %9s %5s %6s %6s %5s %5s%s\n' \
    "$round" "$name" "${requests:--}" "${errors:--}" \
    "$(route_ms "$report" "all requests" p50)" "$(route_ms "$report" "all requests" p95)" \
    "$(route_ms "$report" "POST /cart/checkout" p50)$(route_ms "$report" "POST /cart/{id}/checkout" p50)" \
    "$(route_ms "$report" "POST /checkout/{id}/complete" p50)" "$(route_ms "$report" "POST /checkout/{id}/complete" p95)" \
    "$save_p95" "$pay_p95" "$backlog" "$sales_lag" "$dead" "$gc_max" "$cores" "$busy" "$therm" "$adds"
}

header | tee "$out/summary.txt"
round=1
while [ $round -le "$rounds" ]; do
  # Every other round goes the other way, so a machine that drifts during a run, such as one
  # getting hotter, doesn't always favour the same setting
  if [ $((round % 2)) -eq 1 ]; then
    order=("${settings[@]}")
  else
    order=()
    i=$((${#settings[@]} - 1))
    while [ $i -ge 0 ]; do
      order+=("${settings[$i]}")
      i=$((i - 1))
    done
  fi
  for setting in "${order[@]}"; do
    run "$setting" "$round"
  done
  round=$((round + 1))
done

echo
echo "Times are in ms. save-p95, pay-p95, sales-lag, dead, gc-max and cores are the servers' own"
echo "figures from Prometheus, where cores is their CPU and busy% the whole machine's. Every run's"
echo "report, CPU and the rest of what Prometheus saw are in $out."
