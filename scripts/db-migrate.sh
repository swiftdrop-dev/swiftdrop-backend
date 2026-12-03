#!/usr/bin/env bash
# Explicit Flyway execution. Ordinary application startup does not call this script.
# local  — disposable PostgreSQL only. Neon hosts are refused.
# shared — configured databases, including Neon when the URLs point there.
#          Requires SWIFTDROP_SHARED_MIGRATION_CONFIRM=yes and is never run by deploy.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
MODE="${1:-}"
SERVICES=(
  auth-service
  parcel-service
  pricing-service
  merchant-service
  dispatch-service
  courier-service
  tracking-service
  notification-service
)

if [[ "$MODE" != "local" && "$MODE" != "shared" ]]; then
  echo "Usage: scripts/db-migrate.sh local|shared" >&2
  echo "local migrates a disposable database. shared migrates the configured databases only when SWIFTDROP_SHARED_MIGRATION_CONFIRM=yes." >&2
  exit 2
fi

if [[ "$MODE" == "local" ]]; then
  python3 - <<'PY'
import os, sys
host = os.environ.get("PGHOST", "")
if host not in {"localhost", "127.0.0.1", "postgres"}:
    print("Local migration requires PGHOST=localhost, 127.0.0.1, or the compose service name postgres.", file=sys.stderr)
    sys.exit(1)
keys = []
for key, value in os.environ.items():
    if "neon.tech" in value and (key == "PGHOST" or key.endswith("_URL") or key == "DB_URL"):
        keys.append(key)
if keys:
    print("Local migration refused. These variables point at Neon: " + ", ".join(sorted(keys)), file=sys.stderr)
    sys.exit(1)
PY
fi

if [[ "$MODE" == "shared" ]]; then
  if [[ "${SWIFTDROP_SHARED_MIGRATION_CONFIRM:-}" != "yes" ]]; then
    echo "Shared migration refused. Set SWIFTDROP_SHARED_MIGRATION_CONFIRM=yes to apply pending Flyway migrations, including dispatch V2, to the configured databases." >&2
    exit 1
  fi
  echo "Shared migration will apply pending Flyway versions to the configured database URLs."
  echo "When those URLs are Neon, this changes the shared databases. Deploy does not run this command."
fi

export SWIFTDROP_DB_MIGRATE=true
export SWIFTDROP_MIGRATION_MODE="$MODE"
export SWIFTDROP_MIGRATE_EXIT=true
export SPRING_MAIN_WEB_APPLICATION_TYPE=none
if [[ "$MODE" != "shared" ]]; then
  unset SWIFTDROP_SHARED_MIGRATION_CONFIRM || true
fi

export JAVA_HOME="${JAVA_HOME:-/home/dineth/.jdks/jdk-21}"
export PATH="$JAVA_HOME/bin:/usr/bin:/bin:$PATH"

for service in "${SERVICES[@]}"; do
  echo "Migrating ${service} in ${MODE} mode"
  (
    cd "$ROOT/services/$service"
    ./mvnw -B -ntp spring-boot:run
  )
done

echo "Flyway finished for ${MODE} mode. Application processes exited after migration and schema validation."
