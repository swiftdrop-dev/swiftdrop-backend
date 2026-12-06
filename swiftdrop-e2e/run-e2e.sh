#!/usr/bin/env bash
# One-command SwiftDrop E2E run.
#
#   ./run-e2e.sh                          full suite against BASE_URL (default http://localhost:15173)
#   ./run-e2e.sh --local-stack            bring the local stack up first (DB guard, build, migrate, start, wait)
#   ./run-e2e.sh -- --project=journeys    pass anything after -- to Playwright
#
# Environment:
#   BASE_URL           frontend origin; the API goes through its proxy (AWS: https://app.<domain>)
#   API_URL            API gateway origin, if not the same as BASE_URL
#   E2E_LOCAL_CHECKS   1/0: force database, queue and container checks on or off (default: on for localhost)
#   E2E_RUN_ID         tag for the records this run creates (default: a timestamp)
# Evidence (journey tables, screenshots, redacted traces) goes to artifacts/<run id>/.
set -euo pipefail
cd "$(dirname "$0")"

local_stack=0
while [ $# -gt 0 ]; do
  case "$1" in
    --local-stack) local_stack=1; shift ;;
    --) shift; break ;;
    -h|--help) sed -n '2,14p' "$0"; exit 0 ;;
    *) break ;;
  esac
done

[ -d node_modules ] || npm ci
npx playwright install chromium >/dev/null
[ "$local_stack" = 1 ] && scripts/stack-local.sh up
npx tsc --noEmit
echo "E2E against ${BASE_URL:-http://localhost:15173}"
exec npx playwright test "$@"
