#!/usr/bin/env bash
# Restore a definitions export into a disposable RabbitMQ container.
# This does not touch the swiftdrop namespace or the rabbitmq-data PVC.
# A successful run proves the export can be imported and that a durable queue survives a container restart.
set -euo pipefail

DEFINITIONS="${1:-}"
if [[ ! -f "$DEFINITIONS" ]]; then
  echo "Usage: scripts/rabbitmq-restore-disposable.sh <definitions.json>" >&2
  exit 2
fi
if ! command -v docker >/dev/null 2>&1 || ! docker info >/dev/null 2>&1; then
  echo "Docker is not available. Disposable restore was not executed." >&2
  exit 1
fi

name="swiftdrop-rabbit-restore-$$"
pass="$(python3 - <<'PY'
import secrets
print(secrets.token_hex(16))
PY
)"
cleanup() {
  docker rm -f "$name" >/dev/null 2>&1 || true
}
trap cleanup EXIT

docker run -d --name "$name" \
  -e RABBITMQ_DEFAULT_USER=swiftdrop_restore \
  -e RABBITMQ_DEFAULT_PASS="$pass" \
  rabbitmq:3.13-management-alpine >/dev/null
for _ in $(seq 1 30); do
  if docker exec "$name" rabbitmq-diagnostics -q check_port_connectivity >/dev/null 2>&1; then
    break
  fi
  sleep 2
done
docker cp "$DEFINITIONS" "$name":/tmp/definitions.json
docker exec "$name" rabbitmqctl import_definitions /tmp/definitions.json
docker exec "$name" rabbitmqadmin --username swiftdrop_restore --password "$pass" declare queue name=swiftdrop.restore.probe durable=true >/dev/null
docker restart "$name" >/dev/null
for _ in $(seq 1 30); do
  if docker exec "$name" rabbitmq-diagnostics -q check_port_connectivity >/dev/null 2>&1; then
    break
  fi
  sleep 2
done
docker exec "$name" rabbitmqctl list_queues name durable | grep -q 'swiftdrop.restore.probe'
echo "Disposable RabbitMQ restore imported definitions and kept swiftdrop.restore.probe after a restart."
echo "The cluster PVC was not used."
