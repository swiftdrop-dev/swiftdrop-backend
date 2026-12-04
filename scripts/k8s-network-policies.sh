#!/usr/bin/env bash
# Discover ingress, DNS, and node addresses, then render NetworkPolicies.
# Nothing is applied unless --apply is passed and a policy controller is visible.
# --rollback deletes only SwiftDrop NetworkPolicies. It does not delete PVCs or deployments.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
NAMESPACE="${SWIFTDROP_NAMESPACE:-swiftdrop}"
ACTION="${1:-render}"

fixture() {
  python3 "$ROOT/scripts/render-network-policies.py" \
    --ingress-namespace example-ingress \
    --ingress-label app.kubernetes.io/name=example-ingress \
    --dns-namespace example-dns \
    --dns-label k8s-app=example-dns \
    --node-cidr 192.0.2.10/32
}

if [[ "$ACTION" == "--render-fixture" ]]; then
  fixture
  exit 0
fi

if ! kubectl get namespace "$NAMESPACE" >/dev/null 2>&1; then
  echo "Cluster or namespace ${NAMESPACE} is not reachable. Policies were not applied." >&2
  echo "Schema fixture remains available through --render-fixture." >&2
  exit 1
fi

if [[ "$ACTION" == "--rollback" ]]; then
  kubectl --namespace "$NAMESPACE" delete networkpolicy -l app.kubernetes.io/part-of=swiftdrop
  echo "Deleted SwiftDrop NetworkPolicies in ${NAMESPACE}. Application data was not deleted."
  exit 0
fi

mapfile -t ingress_pods < <(kubectl get pods --all-namespaces -l app.kubernetes.io/name=traefik -o jsonpath='{range .items[*]}{.metadata.namespace}{" "}{.metadata.labels.app\.kubernetes\.io/name}{"\n"}{end}' 2>/dev/null || true)
if [[ "${#ingress_pods[@]}" -eq 0 ]]; then
  echo "No Traefik pods were found. Refusing to guess the ingress namespace or labels." >&2
  exit 1
fi
ingress_namespace="$(printf '%s\n' "${ingress_pods[@]}" | awk '{print $1}' | sort -u)"
if [[ "$(echo "$ingress_namespace" | wc -l)" -ne 1 ]]; then
  echo "Traefik pods span more than one namespace. Refusing to apply policies." >&2
  exit 1
fi

dns_namespace="$(kubectl get svc --all-namespaces -o json | python3 -c '
import json,sys
data=json.load(sys.stdin)
found=[]
for item in data.get("items", []):
    if item["metadata"]["name"] in {"kube-dns", "coredns"}:
        found.append(item["metadata"]["namespace"])
print("\n".join(sorted(set(found))))
')"
if [[ -z "$dns_namespace" || "$(echo "$dns_namespace" | wc -l)" -ne 1 ]]; then
  echo "Could not find a single kube-dns or coredns Service. Refusing to apply policies." >&2
  exit 1
fi
dns_label="$(kubectl get pods -n "$dns_namespace" -l k8s-app=kube-dns -o jsonpath='{.items[0].metadata.labels.k8s-app}' 2>/dev/null || true)"
if [[ "$dns_label" != "kube-dns" ]]; then
  echo "kube-dns pods were not labeled k8s-app=kube-dns in ${dns_namespace}. Refusing to apply policies." >&2
  exit 1
fi

mapfile -t node_ips < <(kubectl get nodes -o jsonpath='{range .items[*]}{.status.addresses[?(@.type=="InternalIP")].address}{"\n"}{end}')
if [[ "${#node_ips[@]}" -eq 0 ]]; then
  echo "No node InternalIP addresses were found. Refusing to apply policies." >&2
  exit 1
fi
cidr_args=()
for ip in "${node_ips[@]}"; do
  [[ -n "$ip" ]] || continue
  cidr_args+=(--node-cidr "${ip}/32")
done

controller="$(kubectl get pods -n kube-system -o name | grep -E 'kube-router|cilium|calico' || true)"
if [[ -z "$controller" ]]; then
  echo "No kube-router, Cilium, or Calico pod was found. NetworkPolicies may not be enforced, so they were not applied." >&2
  exit 1
fi

rendered="$(mktemp)"
python3 "$ROOT/scripts/render-network-policies.py" \
  --ingress-namespace "$ingress_namespace" \
  --ingress-label app.kubernetes.io/name=traefik \
  --dns-namespace "$dns_namespace" \
  --dns-label k8s-app=kube-dns \
  "${cidr_args[@]}" > "$rendered"

if [[ "$ACTION" != "--apply" ]]; then
  cat "$rendered"
  rm -f "$rendered"
  echo "Rendered policies were not applied. Re-run with --apply after reviewing them, or --rollback to remove them." >&2
  exit 0
fi

kubectl apply -f "$rendered"
rm -f "$rendered"
echo "Applied SwiftDrop NetworkPolicies. Roll back with scripts/k8s-network-policies.sh --rollback"
