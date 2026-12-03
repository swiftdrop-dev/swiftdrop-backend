#!/usr/bin/env bash
# Apply the existing SwiftDrop stack in dependency order.
# This script does not delete the cluster, namespace, or persistent volumes.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
NAMESPACE="swiftdrop"
ENV_FILE="${SWIFTDROP_ENV_FILE:-$ROOT/.env}"
TAG="$(tr -d '[:space:]' < "$ROOT/k8s/IMAGE_TAG")"

if [[ ! -f "$ENV_FILE" ]]; then
  echo "Environment file not found: $ENV_FILE" >&2
  exit 1
fi

kubectl apply -f "$ROOT/k8s/namespace.yaml"
kubectl get namespace "$NAMESPACE" >/dev/null

SECRET_ENV="$(mktemp)"
chmod 600 "$SECRET_ENV"
cleanup() {
  rm -f "$SECRET_ENV"
}
trap cleanup EXIT

python3 "$ROOT/scripts/render-k8s-secret-env.py" "$ENV_FILE" > "$SECRET_ENV"

echo "Checking manifests. This deploy does not run Flyway."
python3 "$ROOT/scripts/validate-k8s.py"

echo "Applying service account and configuration"
kubectl apply -f "$ROOT/k8s/serviceaccount.yaml"
kubectl apply -f "$ROOT/k8s/configmap.yaml"

echo "Applying swiftdrop-secrets without printing values"
kubectl create secret generic swiftdrop-secrets \
  --namespace "$NAMESPACE" \
  --from-env-file="$SECRET_ENV" \
  --dry-run=client -o yaml | kubectl apply -f -

echo "Deploying RabbitMQ"
kubectl apply -f "$ROOT/k8s/rabbitmq.yaml"
kubectl rollout status deployment/rabbitmq --namespace "$NAMESPACE" --timeout=900s

echo "Deploying backend services"
for service in auth-service parcel-service pricing-service merchant-service dispatch-service courier-service tracking-service notification-service reporting-service; do
  kubectl apply -f "$ROOT/k8s/services/${service}.yaml"
done
for service in auth-service parcel-service pricing-service merchant-service dispatch-service courier-service tracking-service notification-service reporting-service; do
  if ! kubectl rollout status "deployment/${service}" --namespace "$NAMESPACE" --timeout=600s; then
    echo "Rollout failed for ${service}" >&2
    kubectl get pods --namespace "$NAMESPACE" -l "app.kubernetes.io/name=${service}" >&2
    exit 1
  fi
done

echo "Deploying API Gateway"
kubectl apply -f "$ROOT/k8s/services/api-gateway.yaml"
kubectl rollout status deployment/api-gateway --namespace "$NAMESPACE" --timeout=600s

echo "Deploying frontend and ingress"
kubectl apply -f "$ROOT/k8s/services/frontend.yaml"
kubectl apply -f "$ROOT/k8s/ingress.yaml"
kubectl rollout status deployment/frontend --namespace "$NAMESPACE" --timeout=180s

echo "SwiftDrop tag ${TAG} is rolled out in namespace ${NAMESPACE}"
echo "Workloads stay at one replica. RabbitMQ stays a single persistent broker. No PodDisruptionBudget or HPA was added."
echo "Database migration was not executed. Run scripts/db-migrate.sh only for an explicit local or confirmed shared migration."
kubectl get deploy,svc,ingress,pvc --namespace "$NAMESPACE"
