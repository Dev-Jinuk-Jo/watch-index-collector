#!/usr/bin/env bash
# Keep this standalone helper identical in base templates and their descendants.
# Parse the whole runner before launching long-lived tasks, even if this file is updated.
main() {
  set -uo pipefail

  task=${1:?Task name is required}
  shift
  [[ "$task" =~ ^[a-zA-Z0-9:_-]+$ && $# -gt 0 ]] || exit 2
  case "${CI:-}" in
    true|1) exec "$@" ;;
  esac

  root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P) || exit 1
  original_umask=$(umask)
  umask 077
  directory="$root/.run/logs/$task"
  mkdir -p -- "$directory" || exit 1
  log="$directory/$(date -u +%Y%m%dT%H%M%SZ)-$$.log"
  : >"$log" || exit 1
  : >"$log.active" || exit 1
  printf '[%s] 시작 · 로그: %s\n' "$task" "$log"

  # Keep the log reader outside the command group so shutdown output is drained.
  fifo="$log.pipe"
  mkfifo "$fifo" || { rm -f -- "$log.active"; exit 1; }
  umask "$original_umask"
  (
    trap '' INT TERM HUP
    tee -a "$log" <"$fifo" | awk -v task="$task" '
      task == "dev" || task ~ /^serve:/ {
        if ($0 ~ /https?:\/\/(localhost|127\.0\.0\.1|\[::1\])[:\/]/) {
          print; fflush()
        } else if (match($0, /Tomcat started on port[s]?:? [0-9]+/)) {
          port = substr($0, RSTART, RLENGTH)
          sub(/.* /, "", port)
          scheme = ($0 ~ /\(https\)/) ? "https" : "http"
          print "[" task "] " scheme "://127.0.0.1:" port; fflush()
        }
      }
    '
  ) &
  reader=$!
  # A separate process group forwards signals to tools and their child servers.
  # Explicit stdin inheritance also preserves input when running in the background.
  exec 3<&0
  set -m
  "$@" <&3 >"$fifo" 2>&1 &
  child=$!
  set +m
  interrupted=0
  forward_signal() {
    interrupted=$2
    kill -s "$1" -- "-$child" 2>/dev/null || true
  }
  trap 'forward_signal INT 130' INT
  trap 'forward_signal TERM 143' TERM
  trap 'forward_signal HUP 129' HUP
  while true; do
    wait "$child"
    status=$?
    # wait is interrupted when a trap runs; reap the job before returning.
    kill -0 "$child" 2>/dev/null || break
  done
  wait "$reader"
  reader_status=$?
  trap - INT TERM HUP
  exec 3<&-
  rm -f -- "$fifo"
  if [[ "$status" -eq 0 && "$reader_status" -ne 0 ]]; then status=$reader_status; fi
  if [[ "$interrupted" -ne 0 ]]; then status=$interrupted; fi
  rm -f -- "$log.active"

  # Only completed logs created by this helper are eligible for pruning.
  count=0
  while IFS= read -r old; do
    [[ -f "$old" && ! -e "$old.active" ]] || continue
    count=$((count + 1))
    if [[ "$count" -gt 20 ]]; then rm -f -- "$old"; fi
  done < <(printf '%s\n' "$directory"/[0-9]*T[0-9]*Z-[0-9]*.log | LC_ALL=C sort -r)

  if [[ "$status" -eq 0 ]]; then
    printf '[%s] 성공 · 로그: %s\n' "$task" "$log"
  else
    printf '[%s] 실패 (exit %s) · 로그: %s\n' "$task" "$status" "$log" >&2
    tail -n 40 -- "$log" >&2
  fi
  exit "$status"
}
main "$@"
