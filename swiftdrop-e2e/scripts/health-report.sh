#!/usr/bin/env bash
# Phase 1 health report for the local compose stack (markdown on stdout).
# Never prints tokens, passwords or connection strings.
set -uo pipefail
E2E_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ROOT="$(cd "$E2E_DIR/.." && pwd)"
ENV_FILE="${SWIFTDROP_E2E_ENV_FILE:-$E2E_DIR/.env.local}"
GW="${API_URL:-http://localhost:18080}"
P="${E2E_CONTAINER_PREFIX:-$(sed -n 's/^SWIFTDROP_CONTAINER_PREFIX=//p' "$ENV_FILE" 2>/dev/null)}"; P="${P:-swiftdrop}"
compose() { docker compose --project-directory "$ROOT" -f "$ROOT/docker-compose.yml" --env-file "$ENV_FILE" "$@"; }
pgq() { docker exec "$P-postgres" psql -U postgres -d "$1" -tAc "$2" 2>/dev/null; }

login() {  # seed users exist only with the dev profile (local stack)
  curl -s -m 10 -H 'content-type: application/json' \
    -d "{\"email\":\"$1@demo.com\",\"password\":\"demo1234\"}" "$GW/api/v1/auth/login" \
    | jq -r '.accessToken // .token // empty'
}
ADMIN="$(login admin)"; DISP="$(login dispatcher)"
code() { curl -s -o /dev/null -m 10 -w '%{http_code}' ${2:+-H "Authorization: Bearer $2"} "$GW$1"; }

# service | port | database | gateway probe (path, token var)
ROWS="auth-service|8081|auth_db|/api/v1/auth/admin/stats|ADMIN
parcel-service|8082|parcel_db|/api/v1/parcels/admin/summary|ADMIN
pricing-service|8083|pricing_db|/api/v1/zones|
merchant-service|8084|merchantdb|/api/v1/merchants/admin/summary|ADMIN
dispatch-service|8085|dispatcherdb|/api/v1/dispatch/jobs/summary|DISP
courier-service|8086|courier_db|/api/v1/couriers|DISP
tracking-service|8087|tracking_db|/api/v1/tracking/public/SWF-0000-HEALTH0|
notification-service|8088|notification_db|/api/v1/notifications/unread-count|ADMIN
reporting-service|8090|-|/api/v1/reports/dashboard-kpis|ADMIN
api-gateway|8080|-|/actuator/health|"

echo "seed logins: admin=$([ -n "$ADMIN" ] && echo ok || echo FAIL) dispatcher=$([ -n "$DISP" ] && echo ok || echo FAIL)"
echo
echo "| Service | health / live / ready | DB · Flyway version | Hibernate validate | RabbitMQ | Via gateway | ERROR lines | Started in | Memory (used / limit) |"
echo "|---|---|---|---|---|---|---|---|---|"
STATS="$(docker stats --no-stream --format '{{.Name}}|{{.MemUsage}}')"
while IFS='|' read -r svc port db path tok; do
  c="$P-$svc"
  h=$(curl -s -m 5 "http://127.0.0.1:1$port/actuator/health" | jq -r .status 2>/dev/null)
  l=$(curl -s -m 5 "http://127.0.0.1:1$port/actuator/health/liveness" | jq -r .status 2>/dev/null)
  r=$(curl -s -m 5 "http://127.0.0.1:1$port/actuator/health/readiness" | jq -r .status 2>/dev/null)
  logs="$(docker logs "$c" 2>&1)"
  if [ "$db" = "-" ]; then dbcol="no DB"; hv="n/a"; else
    v=$(pgq "$db" "select max(version::int) from flyway_schema_history where success")
    n=$(pgq "$db" "select count(*) from flyway_schema_history where not success")
    dbcol="$db · V${v:-?}$([ "${n:-0}" != 0 ] && echo " ($n failed)")"
    if echo "$logs" | grep -qiE 'Schema-validation|SchemaManagementException'; then hv="FAILED"; elif [ "$r" = UP ]; then hv="passed"; else hv="?"; fi
  fi
  if echo "$logs" | grep -qE 'Created new connection: rabbitConnectionFactory'; then mq="connected"; elif echo "$logs" | grep -qiE 'AmqpConnectException|Connection refused.*5672'; then mq="FAILED"; else mq="not used"; fi
  t=""; [ -n "$tok" ] && t="${!tok}"
  gwc=$(code "$path" "$t")
  errs=$(echo "$logs" | grep -cE '^\S+\s+ERROR |\bERROR [0-9]+ ---')
  st=$(echo "$logs" | grep -oE 'Started \w+ in [0-9.]+ seconds' | tail -1 | grep -oE '[0-9.]+ seconds')
  mem=$(echo "$STATS" | grep "^$c|" | cut -d'|' -f2 | sed 's/ //g')
  echo "| $svc | ${h:-DOWN} / ${l:-?} / ${r:-?} | $dbcol | $hv | $mq | \`GET ${path}\` → $gwc | $errs | ${st:-?} | $mem |"
done <<< "$ROWS"
for c in "$P-postgres" "$P-rabbitmq" "$P-frontend"; do
  echo "| ${c#"$P"-} | $(docker inspect -f '{{.State.Health.Status}}' $c 2>/dev/null) | | | | | | | $(echo "$STATS" | grep "^$c|" | cut -d'|' -f2 | sed 's/ //g') |"
done
