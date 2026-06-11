#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
RUN_ID="$(date -u +%Y%m%dT%H%M%SZ)"
RUN_DIR="$ROOT/runs"
RAW="$RUN_DIR/$RUN_ID.json"
REPORT="$RUN_DIR/$RUN_ID.md"
LATEST="$ROOT/latest.md"
JFR_FILE="$RUN_ID-tuned-hybrid.jfr"
PINNED_EVENTS="$RUN_DIR/$RUN_ID-virtual-thread-pinned.txt"
HOST="${KARATE_BENCH_HOST:-localhost}"
READY_TIMEOUT="${KARATE_BENCH_READY_TIMEOUT:-2s}"
LOAD_TIMEOUT="${KARATE_BENCH_LOAD_TIMEOUT:-10s}"

mkdir -p "$RUN_DIR"

cd "$ROOT"
compose=(docker compose)
if [[ -n "${KARATE_BASELINE_IMAGE:-}" ]]; then
  compose+=(--profile baseline)
fi

KARATE_BENCH_JFR="$JFR_FILE" "${compose[@]}" up -d --build
trap 'docker compose down -v' EXIT

wait_for_ready() {
  local name="$1"
  local url="$2"
  local mode="$3"
  local probe="$RUN_DIR/$RUN_ID-$name-ready.txt"
  local extra=()
  if [[ "$mode" == "h1" ]]; then
    extra+=("--h1")
  fi
  for _ in $(seq 1 60); do
    timeout "$READY_TIMEOUT" h2load -N "$READY_TIMEOUT" -n 1 -c 1 -m 1 "${extra[@]}" "$url" > "$probe" 2>&1 || true
    if grep -q "1 succeeded" "$probe"; then
      return 0
    fi
    sleep 1
  done
  echo "$name did not become ready at $url" >&2
  docker compose logs "$name" >&2
  exit 1
}

run_h2load() {
  local name="$1"
  local url="$2"
  local mode="$3"
  local out="$RUN_DIR/$RUN_ID-$name.txt"
  local extra=()
  if [[ "$mode" == "h1" ]]; then
    extra+=("--h1")
  fi
  timeout "$LOAD_TIMEOUT" h2load -N "$LOAD_TIMEOUT" \
    -n "${KARATE_BENCH_REQUESTS:-20000}" \
    -c "${KARATE_BENCH_CONNECTIONS:-100}" \
    -m "${KARATE_BENCH_STREAMS:-100}" \
    "${extra[@]}" "$url" | tee "$out"
  if ! grep -q " ${KARATE_BENCH_REQUESTS:-20000} succeeded" "$out"; then
    echo "$name did not complete all requests successfully; see $out" >&2
    exit 1
  fi
}

if [[ -n "${KARATE_BASELINE_IMAGE:-}" ]]; then
  wait_for_ready baseline-old "https://$HOST:18442/health" h1
  baseline_h1="$(run_h2load baseline-old-h1 "https://$HOST:18442/health" h1)"
fi
wait_for_ready tuned-hybrid "https://$HOST:18443/health" h2
wait_for_ready tuned-pure-netty "https://$HOST:18444/health" h2
hybrid_h2="$(run_h2load tuned-hybrid-h2 "https://$HOST:18443/health" h2)"
hybrid_h1="$(run_h2load tuned-hybrid-h1 "https://$HOST:18443/health" h1)"
netty_h2="$(run_h2load tuned-pure-netty-h2 "https://$HOST:18444/health" h2)"

docker compose exec -T tuned-hybrid jcmd 1 JFR.dump "filename=/bench/out/$JFR_FILE"
docker compose stop -t 30 tuned-hybrid
if ! command -v jfr >/dev/null 2>&1; then
  echo "jfr command not found; cannot verify virtual-thread pinning" >&2
  exit 1
fi
jfr print --events jdk.VirtualThreadPinned "$RUN_DIR/$JFR_FILE" > "$PINNED_EVENTS"
if [[ -s "$PINNED_EVENTS" ]]; then
  echo "virtual-thread pinning detected; see $PINNED_EVENTS" >&2
  exit 1
fi

extract_rps() {
  awk '/finished in/ { for (i = 1; i <= NF; i++) if ($i == "req/s,") print $(i-1) }' "$1" | tail -1
}

cat > "$RAW" <<JSON
{
  "run_id": "$RUN_ID",
  "requests": ${KARATE_BENCH_REQUESTS:-20000},
  "connections": ${KARATE_BENCH_CONNECTIONS:-100},
  "streams": ${KARATE_BENCH_STREAMS:-100},
  "results": {
    $(if [[ -n "${KARATE_BASELINE_IMAGE:-}" ]]; then cat <<BASELINE
    "baseline_old_h1": {
      "rps": "$(extract_rps "$RUN_DIR/$RUN_ID-baseline-old-h1.txt")",
      "output_file": "runs/$RUN_ID-baseline-old-h1.txt"
    },
BASELINE
    fi)
    "tuned_hybrid_h2": {
      "rps": "$(extract_rps "$RUN_DIR/$RUN_ID-tuned-hybrid-h2.txt")",
      "output_file": "runs/$RUN_ID-tuned-hybrid-h2.txt",
      "jfr_file": "runs/$JFR_FILE",
      "virtual_thread_pinned_events": "runs/$RUN_ID-virtual-thread-pinned.txt"
    },
    "tuned_hybrid_h1": {
      "rps": "$(extract_rps "$RUN_DIR/$RUN_ID-tuned-hybrid-h1.txt")",
      "output_file": "runs/$RUN_ID-tuned-hybrid-h1.txt"
    },
    "tuned_pure_netty_h2": {
      "rps": "$(extract_rps "$RUN_DIR/$RUN_ID-tuned-pure-netty-h2.txt")",
      "output_file": "runs/$RUN_ID-tuned-pure-netty-h2.txt"
    }
  }
}
JSON

cat > "$REPORT" <<MD
# Mock Server Benchmark $RUN_ID

| Variant | Protocol | RPS | Raw Output |
|---|---:|---:|---|
$(if [[ -n "${KARATE_BASELINE_IMAGE:-}" ]]; then echo "| baseline-old | HTTP/1.1 | $(extract_rps "$RUN_DIR/$RUN_ID-baseline-old-h1.txt") | runs/$RUN_ID-baseline-old-h1.txt |"; fi)
| tuned-hybrid | HTTP/2 | $(extract_rps "$RUN_DIR/$RUN_ID-tuned-hybrid-h2.txt") | runs/$RUN_ID-tuned-hybrid-h2.txt |
| tuned-hybrid | HTTP/1.1 fallback | $(extract_rps "$RUN_DIR/$RUN_ID-tuned-hybrid-h1.txt") | runs/$RUN_ID-tuned-hybrid-h1.txt |
| tuned-pure-netty | HTTP/2 | $(extract_rps "$RUN_DIR/$RUN_ID-tuned-pure-netty-h2.txt") | runs/$RUN_ID-tuned-pure-netty-h2.txt |

Hybrid JFR output: \`runs/$JFR_FILE\`

Virtual-thread pinning check output: \`runs/$RUN_ID-virtual-thread-pinned.txt\`

\`\`\`bash
jfr print --events jdk.VirtualThreadPinned docs/benchmark/mock-server/runs/$JFR_FILE
\`\`\`
MD

cp "$REPORT" "$LATEST"
echo "wrote $REPORT"
