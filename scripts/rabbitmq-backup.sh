#!/usr/bin/env bash
# Backup RabbitMQ without deleting rabbitmq-data.
# definitions — export exchanges, queues, and users from the running broker. Message bodies are not included.
# quiesced    — stop the broker, archive the existing volume, then start the broker again.
#               Requires SWIFTDROP_RABBITMQ_QUIESCE=yes. A live tar of the data directory is refused.
set -euo pipefail

NAMESPACE="${SWIFTDROP_NAMESPACE:-swiftdrop}"
MODE="${1:-}"
DEST="${2:-}"

if [[ "$MODE" != "definitions" && "$MODE" != "quiesced" ]]; then
  echo "Usage: scripts/rabbitmq-backup.sh definitions|quiesced <output-file>" >&2
  exit 2
fi
if [[ -z "$DEST" || -e "$DEST" ]]; then
  echo "Choose a new output file path. Existing files are not overwritten." >&2
  exit 2
fi
mkdir -p "$(dirname "$DEST")"
umask 077

if [[ "$MODE" == "definitions" ]]; then
  tmp="$(mktemp)"
  chmod 600 "$tmp"
  cleanup() { rm -f "$tmp"; }
  trap cleanup EXIT
  kubectl --namespace "$NAMESPACE" exec deploy/rabbitmq -- rabbitmqctl export_definitions - > "$tmp"
  mv "$tmp" "$DEST"
  trap - EXIT
  chmod 600 "$DEST"
  echo "Wrote RabbitMQ definitions to ${DEST}. The file contains password hashes. Do not print it."
  echo "This is not a message-store backup. Queue bodies remain only on the PVC until a quiesced archive is taken."
  exit 0
fi

if [[ "${SWIFTDROP_RABBITMQ_QUIESCE:-}" != "yes" ]]; then
  echo "Refusing to stop the live broker. Set SWIFTDROP_RABBITMQ_QUIESCE=yes for an offline archive of the existing PVC." >&2
  exit 1
fi

started=0
restore_broker() {
  kubectl --namespace "$NAMESPACE" delete pod rabbitmq-volume-archive --ignore-not-found --wait=false >/dev/null 2>&1 || true
  if [[ "$started" -eq 1 ]]; then
    kubectl --namespace "$NAMESPACE" scale deployment/rabbitmq --replicas=1 >/dev/null
  fi
}
trap restore_broker EXIT

kubectl --namespace "$NAMESPACE" scale deployment/rabbitmq --replicas=0
started=1
kubectl --namespace "$NAMESPACE" wait --for=delete pod --selector app.kubernetes.io/name=rabbitmq --timeout=180s

kubectl --namespace "$NAMESPACE" apply -f - <<'EOF'
apiVersion: v1
kind: Pod
metadata:
  name: rabbitmq-volume-archive
  namespace: swiftdrop
  labels:
    app.kubernetes.io/name: rabbitmq-volume-archive
    app.kubernetes.io/part-of: swiftdrop
spec:
  restartPolicy: Never
  automountServiceAccountToken: false
  securityContext:
    runAsNonRoot: true
    runAsUser: 999
    runAsGroup: 999
    fsGroup: 999
    seccompProfile:
      type: RuntimeDefault
  containers:
    - name: archive
      image: rabbitmq:3.13-management-alpine
      imagePullPolicy: IfNotPresent
      command: ["tar", "-C", "/var/lib/rabbitmq", "-cf", "/archive/rabbitmq-data.tar", "."]
      securityContext:
        allowPrivilegeEscalation: false
        capabilities:
          drop: ["ALL"]
      volumeMounts:
        - name: data
          mountPath: /var/lib/rabbitmq
        - name: archive
          mountPath: /archive
  volumes:
    - name: data
      persistentVolumeClaim:
        claimName: rabbitmq-data
    - name: archive
      emptyDir: {}
EOF

kubectl --namespace "$NAMESPACE" wait --for=condition=Ready pod/rabbitmq-volume-archive --timeout=30s || true
kubectl --namespace "$NAMESPACE" wait --for=jsonpath='{.status.phase}'=Succeeded pod/rabbitmq-volume-archive --timeout=180s
kubectl --namespace "$NAMESPACE" cp rabbitmq-volume-archive:/archive/rabbitmq-data.tar "$DEST"
chmod 600 "$DEST"
echo "Wrote a quiesced RabbitMQ data archive to ${DEST}. The PVC was not deleted."
