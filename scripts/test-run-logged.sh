#!/usr/bin/env bash
set -euo pipefail
set -m
root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
temporary=$(mktemp -d)
active=''
cleanup() {
  if [[ -n "$active" ]]; then kill -TERM "$active" 2>/dev/null || true; wait "$active" 2>/dev/null || true; fi
  rm -rf -- "$temporary"
}
trap cleanup EXIT
mkdir -p "$temporary/scripts"
cp "$root/scripts/run-logged.sh" "$temporary/scripts/"
runner="$temporary/scripts/run-logged.sh"
export CI=false

bash "$runner" success bash -c 'printf "stdout:%s\n" "$1"; printf "stderr\n" >&2' _ 'literal $() space' >"$temporary/success.out" 2>&1
grep -q '성공' "$temporary/success.out"
! grep -q 'stdout:' "$temporary/success.out"
grep -Fq 'stdout:literal $() space' "$temporary"/.run/logs/success/*.log
grep -q stderr "$temporary"/.run/logs/success/*.log
printf 'input\n' | bash "$runner" stdin bash -c 'read -r value; printf "%s\n" "$value"' >"$temporary/stdin.out"
grep -q '^input$' "$temporary"/.run/logs/stdin/*.log

status=0
bash "$runner" failure bash -c 'for ((i=1;i<=100;i++)); do printf "line-%s\n" "$i"; done; exit 17' >"$temporary/failure.out" 2>&1 || status=$?
[[ "$status" -eq 17 ]]
grep -q '^line-100$' "$temporary/failure.out"
! grep -q '^line-1$' "$temporary/failure.out"
grep -q '^line-1$' "$temporary"/.run/logs/failure/*.log

CI=true bash "$runner" ci bash -c 'echo ci-visible; exit 0' >"$temporary/ci.out"
grep -q '^ci-visible$' "$temporary/ci.out"
[[ ! -d "$temporary/.run/logs/ci" ]]

mkdir -p "$temporary/.run/logs/retention"
for ((i=1;i<=25;i++)); do
  printf -v file '%s/.run/logs/retention/20000101T000000Z-%03d.log' "$temporary" "$i"
  : >"$file"
done
: >"$temporary/.run/logs/retention/20000101T000000Z-001.log.active"
bash "$runner" retention true >"$temporary/retention.out"
[[ -f "$temporary/.run/logs/retention/20000101T000000Z-001.log" ]]
[[ $(find "$temporary/.run/logs/retention" -name '*.log' | wc -l | tr -d ' ') -eq 21 ]]

bash "$runner" concurrent bash -c 'echo first; sleep 0.1' >"$temporary/first.out" &
first=$!
bash "$runner" concurrent bash -c 'echo second; sleep 0.1' >"$temporary/second.out" &
second=$!
wait "$first"
wait "$second"
[[ $(find "$temporary/.run/logs/concurrent" -name '*.log' | wc -l | tr -d ' ') -eq 2 ]]

bash "$runner" dev bash -c 'echo "Tomcat started on port 12346 (http) with context path"' >"$temporary/tomcat.out"
grep -q 'http://127.0.0.1:12346' "$temporary/tomcat.out"

for signal in TERM INT HUP; do
  bash "$runner" dev bash -c '
    sleep 30 &
    descendant=$!
    echo "$descendant" >"$1"
    trap '\''wait "$descendant" 2>/dev/null; echo shutdown-complete; exit 0'\'' TERM INT HUP
    echo "Local: http://127.0.0.1:12345"
    wait "$descendant"
  ' _ "$temporary/$signal.pid" >"$temporary/$signal.out" 2>&1 &
  active=$!
  ready=false
  for ((i=0;i<100;i++)); do
    if grep -q 'http://127.0.0.1:12345' "$temporary/$signal.out"; then ready=true; break; fi
    sleep 0.05
  done
  $ready
  kill -s "$signal" "$active"
  status=0
  wait "$active" || status=$?
  active=''
  case "$signal" in TERM) expected=143 ;; INT) expected=130 ;; HUP) expected=129 ;; esac
  [[ "$status" -eq "$expected" ]]
  grep -q shutdown-complete "$temporary/$signal.out"
  descendant=$(cat "$temporary/$signal.pid")
  ! kill -0 "$descendant" 2>/dev/null
done
echo 'PASS: local logs, failure tail, exit status, stdin/arguments, CI, retention, concurrency, live URL and signals'
