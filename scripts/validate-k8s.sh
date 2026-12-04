#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
python3 "$ROOT/scripts/validate-k8s.py"

if command -v kubeconform >/dev/null 2>&1; then
  KUBECONFORM=(kubeconform)
else
  TOOL_DIR="${TMPDIR:-/tmp}/swiftdrop-kubeconform"
  mkdir -p "$TOOL_DIR"
  if [[ ! -x "$TOOL_DIR/kubeconform" ]]; then
    curl -fsSL "https://github.com/yannh/kubeconform/releases/download/v0.6.7/kubeconform-linux-amd64.tar.gz" \
      | tar -xz -C "$TOOL_DIR" kubeconform
  fi
  KUBECONFORM=("$TOOL_DIR/kubeconform")
fi

render() {
  kubectl kustomize "$1" | "${KUBECONFORM[@]}" \
    -strict \
    -summary \
    -ignore-missing-schemas \
    -kubernetes-version 1.29.0
}

render "$ROOT/k8s"
render "$ROOT/deploy/cloud"
"$ROOT/scripts/k8s-network-policies.sh" --render-fixture | "${KUBECONFORM[@]}" \
  -strict \
  -summary \
  -ignore-missing-schemas \
  -kubernetes-version 1.29.0
