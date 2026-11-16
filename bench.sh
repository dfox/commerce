#!/usr/bin/env bash
# Compares settings of the cluster under the same load, in a way that can be repeated:
#
#   ./bench.sh before=HEAD~1 after=HEAD 'gc4=HEAD -XX:ParallelGCThreads=4'
#
# A setting is a name, a git ref, and any JVM options for its servers. Each ref is built once, in a
# worktree of its own under build/bench, and "." builds this checkout as it is, uncommitted changes
# and all. Then, in rounds, each setting resets Kafka, Redis and OpenSearch, starts the cluster, waits
# for it to settle, warms it up with a run that isn't counted, resets the save timings, and sends the
# shoppers with one seed. Every run's report, save timings and CPU go in build/bench/<time>, and a
# table at the end has a row for each run. See docs/shoppers.md#comparing-settings.
#
# Options, before the settings:
#   --rounds <n>      How many times to run each setting (default 2)
#   --warmup <args>   The shoppers' options for the warm-up (default: --profile heavy --duration 30s --seed 1)
# Anything after -- goes to the shoppers for the run that counts (default: --profile heavy --duration 2m --seed 2).
#
# It runs its own cluster, so ports 8080 to 8083 must be free, and it deletes what the application
# keeps on Kafka, Redis and OpenSearch, as ./reset.sh does.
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

# Builds a ref once, and says where its install is. A ref is built by its commit, so two settings
# on the same commit share a build.
mkdir -p build/bench/worktrees
install_of() {
  local ref=$1
  if [ "$ref" = "." ]; then
    echo "$root/commerce-app/build/install/commerce-app"
    return
  fi
  local commit
  commit=$(git rev-parse --verify --quiet "$ref^{commit}") || { echo "Not a git ref: $ref" >&2; exit 2; }
  echo "$root/build/bench/worktrees/$commit/commerce-app/build/install/commerce-app"
}
build() {
  local ref=$1
  if [ "$ref" = "." ]; then
    echo "Building this checkout"
    ./gradlew -q :commerce-app:installDist
    return
  fi
  local commit dir
  commit=$(git rev-parse --verify "$ref^{commit}")
  dir=build/bench/worktrees/$commit
  if [ ! -d "$dir" ]; then
    git worktree add --detach "$dir" "$commit" > /dev/null
  fi
  echo "Building $ref ($commit) in $dir"
  (cd "$dir" && ./gradlew -q :commerce-app:installDist)
}

built=" "
for setting in "${settings[@]}"; do
  case "$built" in
    *" $(install_of "$(ref_of "$setting")") "*) continue ;;
  esac
  built="$built$(install_of "$(ref_of "$setting")") "
  build "$(ref_of "$setting")"
  if [ ! -x "$(install_of "$(ref_of "$setting")")/bin/commerce-app" ]; then
    echo "Building $(ref_of "$setting") didn't make an install" >&2
    exit 1
  fi
done
./gradlew -q :commerce-shoppers:installDist
shoppers=commerce-shoppers/build/install/commerce-shoppers/bin/commerce-shoppers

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

node_pids() {
  local port
  for port in 8081 8082 8083; do
    lsof -t -i ":$port" -s TCP:LISTEN || true
  done
}

# A process's CPU time in seconds, from ps's [[dd-]hh:]mm:ss.cc, or 0 if it has stopped
cpu_seconds() {
  { ps -o time= -p "$1" || true; } | awk 'END { if (NR == 0) print 0 } {
    n = split($1, d, "-"); days = (n == 2) ? d[1] : 0; t = d[n]
    n = split(t, p, ":"); s = 0
    for (i = 1; i <= n; i++) s = s * 60 + p[i]
    print s + days * 86400
  }'
}

# Each server writes its save timings when sent kill -5, and starts counting again from there
dump_timings() {
  local pid
  for pid in $(node_pids); do
    kill -5 "$pid" || true
  done
}

run() {
  local setting=$1 round=$2
  local name ref opts dir
  name=$(name_of "$setting")
  ref=$(ref_of "$setting")
  opts=$(opts_of "$setting")
  dir=$out/$round-$name
  mkdir -p "$dir"
  echo "Round $round, $name: $ref ${opts}"

  ./reset.sh > "$dir/reset.log" 2>&1
  COMMERCE_INSTALL=$(install_of "$ref") COMMERCE_NODE_OPTS=$opts ./start-cluster.sh > "$dir/cluster.log" 2>&1 &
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

  local pids
  pids=$(node_pids)
  dump_timings
  local cpu_before=0 pid
  for pid in $pids; do
    cpu_before=$(echo "$cpu_before + $(cpu_seconds "$pid")" | bc)
  done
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
  local cpu_after=0
  for pid in $pids; do
    cpu_after=$(echo "$cpu_after + $(cpu_seconds "$pid")" | bc)
  done
  echo "$cpu_before $cpu_after $((ended - started))" > "$dir/nodes-cpu.txt"

  # Counted just before, since a server writes its timings a moment after it's asked, so counting
  # after the first kill -5 could still take in the warm-up's
  local lines=() port
  for port in 8081 8082 8083; do
    lines+=("$(wc -l < "build/cluster/node-$port.log")")
  done
  dump_timings
  sleep 2
  local i=0
  for port in 8081 8082 8083; do
    # The table, without the lines that EventLogger writes in among it, which start with a date
    tail -n "+$((lines[i] + 1))" "build/cluster/node-$port.log" \
      | sed -n '/^Save timings since the last/,$p' | grep -Ev '^[0-9]{4}-[0-9]{2}-[0-9]{2} ' > "$dir/timings-$port.txt" || true
    i=$((i + 1))
  done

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
  printf '%-5s %-12s %8s %6s %6s %6s %9s %9s %9s %8s %6s %5s %5s\n' \
    round setting requests errors p50 p95 start-p50 done-p50 done-p95 backlog cores busy% therm
}

summarise() {
  local round=$1 name=$2 dir=$3 report=$3/report.txt
  local requests errors backlog cores busy therm adds
  requests=$(awk '/^all requests /{ print $3; exit }' "$report")
  errors=$(awk '/^all requests /{ print $4; exit }' "$report")
  # The largest backlog the progress lines showed
  backlog=$(awk '{ for (i = 1; i < NF; i++) if ($i == "backlog" && $(i + 1) > m) m = $(i + 1) } END { print m + 0 }' "$report")
  # The three servers' CPU, as cores used on average over the run
  cores=$(awk '{ printf "%.2f", ($2 - $1) / $3 }' "$dir/nodes-cpu.txt")
  busy=$(awk 'NR > 1 { for (i = 1; i <= NF; i++) if ($i == "idle") { v = $(i - 1); sub(/%/, "", v); s += 100 - v; n++ } } END { if (n) printf "%.0f", s / n; else print "-" }' "$dir/cpu.txt")
  # pmset says "No ... has been recorded" for each kind of warning when there's been none
  if grep -qv -e '^Note: No ' -e '^$' "$dir/therm-before.txt" "$dir/therm-after.txt"; then therm=warn; else therm=ok; fi
  if grep -q '^The shop adds up' "$report"; then adds=""; else adds="  doesn't add up"; fi
  printf '%-5s %-12s %8s %6s %6s %6s %9s %9s %9s %8s %6s %5s %5s%s\n' \
    "$round" "$name" "${requests:--}" "${errors:--}" \
    "$(route_ms "$report" "all requests" p50)" "$(route_ms "$report" "all requests" p95)" \
    "$(route_ms "$report" "POST /cart/{id}/checkout" p50)" \
    "$(route_ms "$report" "POST /checkout/{id}/complete" p50)" "$(route_ms "$report" "POST /checkout/{id}/complete" p95)" \
    "$backlog" "$cores" "$busy" "$therm" "$adds"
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
echo "Times are in ms. cores is the three servers' CPU, busy% the whole machine's. Every run's"
echo "report and save timings are in $out."
