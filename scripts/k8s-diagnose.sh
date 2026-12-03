#!/usr/bin/env bash
# Show readiness, restarts, and broker queue depth. Does not print Secret values or environment variables.
set -euo pipefail

NAMESPACE="${SWIFTDROP_NAMESPACE:-swiftdrop}"
if ! kubectl --namespace "$NAMESPACE" get pods >/dev/null 2>&1; then
  echo "Namespace ${NAMESPACE} is not reachable. Diagnostics were not collected." >&2
  exit 1
fi

echo "Pods"
kubectl --namespace "$NAMESPACE" get pods -o wide
echo
echo "Deployments"
kubectl --namespace "$NAMESPACE" get deploy
echo
echo "Recent events"
kubectl --namespace "$NAMESPACE" get events --sort-by=.lastTimestamp | tail -n 40
echo
echo "Non-ready pod logs"
python3 - "$NAMESPACE" <<'PY'
import json, re, subprocess, sys
namespace = sys.argv[1]
raw = subprocess.check_output(["kubectl", "--namespace", namespace, "get", "pods", "-o", "json"])
pods = json.loads(raw)["items"]
for pod in pods:
    name = pod["metadata"]["name"]
    phase = pod.get("status", {}).get("phase", "")
    ready = True
    for status in pod.get("status", {}).get("containerStatuses") or []:
        if not status.get("ready", False) or status.get("restartCount", 0):
            ready = False
    if phase == "Running" and ready:
        continue
    print(f"--- logs {name} ---")
    completed = subprocess.run(
        ["kubectl", "--namespace", namespace, "logs", name, "--tail=80", "--all-containers", "--prefix"],
        check=False,
        text=True,
        capture_output=True,
    )
    redacted = re.sub(
        r"(?i)(password|secret|token|authorization)(\s*[=:]\s*)(\S+)",
        r"\1\2[redacted]",
        completed.stdout + completed.stderr,
    )
    print(redacted, end="" if redacted.endswith("\n") or not redacted else "\n")
PY

if kubectl --namespace "$NAMESPACE" get pod -l app.kubernetes.io/name=rabbitmq -o jsonpath='{.items[0].status.phase}' 2>/dev/null | grep -q Running; then
  echo
  echo "RabbitMQ queue depth"
  kubectl --namespace "$NAMESPACE" exec deploy/rabbitmq -- rabbitmqctl list_queues name messages messages_ready messages_unacknowledged
fi
