#!/usr/bin/env bash
# Build the images referenced by k8s/ and import them into the existing k3d cluster.
# Does not create or delete the cluster.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TAG="$(tr -d '[:space:]' < "$ROOT/k8s/IMAGE_TAG")"
FRONTEND_ROOT="$(cd "$ROOT/../swiftdrop-frontend" && pwd)"
CLUSTER="${SWIFTDROP_K3D_CLUSTER:-swiftdrop-local}"

if [[ -f "$FRONTEND_ROOT/.env" ]]; then
  set -a
  # shellcheck disable=SC1091
  source "$FRONTEND_ROOT/.env"
  set +a
fi

build() {
  local image="$1"
  local context="$2"
  shift 2
  echo "Building ${image}"
  docker build --tag "${image}" "$@" "${context}"
}

build "swiftdrop/api-gateway:${TAG}" "$ROOT/api-gateway"
build "swiftdrop/auth-service:${TAG}" "$ROOT/services/auth-service"
build "swiftdrop/parcel-service:${TAG}" "$ROOT/services/parcel-service"
build "swiftdrop/pricing-service:${TAG}" "$ROOT/services/pricing-service"
build "swiftdrop/merchant-service:${TAG}" "$ROOT/services/merchant-service"
build "swiftdrop/dispatch-service:${TAG}" "$ROOT/services/dispatch-service"
build "swiftdrop/courier-service:${TAG}" "$ROOT/services/courier-service"
build "swiftdrop/tracking-service:${TAG}" "$ROOT/services/tracking-service"
build "swiftdrop/notification-service:${TAG}" "$ROOT/services/notification-service"
build "swiftdrop/reporting-service:${TAG}" "$ROOT/services/reporting-service"
build "swiftdrop/frontend:${TAG}" "$FRONTEND_ROOT" \
  --build-arg "VITE_API_BASE_URL=/api/v1" \
  --build-arg "VITE_GOOGLE_CLIENT_ID=${VITE_GOOGLE_CLIENT_ID:-}"

if command -v k3d >/dev/null 2>&1 && k3d cluster list 2>/dev/null | grep -q "$CLUSTER"; then
  echo "Importing tag ${TAG} into k3d cluster ${CLUSTER}"
  k3d image import \
    "swiftdrop/api-gateway:${TAG}" \
    "swiftdrop/auth-service:${TAG}" \
    "swiftdrop/parcel-service:${TAG}" \
    "swiftdrop/pricing-service:${TAG}" \
    "swiftdrop/merchant-service:${TAG}" \
    "swiftdrop/dispatch-service:${TAG}" \
    "swiftdrop/courier-service:${TAG}" \
    "swiftdrop/tracking-service:${TAG}" \
    "swiftdrop/notification-service:${TAG}" \
    "swiftdrop/reporting-service:${TAG}" \
    "swiftdrop/frontend:${TAG}" \
    --cluster "$CLUSTER"
else
  echo "k3d cluster ${CLUSTER} is not running; images were built locally only" >&2
fi
