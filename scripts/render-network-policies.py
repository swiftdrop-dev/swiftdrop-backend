#!/usr/bin/env python3
"""Render SwiftDrop NetworkPolicies from discovered selectors.

This file has no default ingress or DNS selectors. The apply script must pass
values it observed on the cluster. Fixture values are only for schema checks.
"""

from __future__ import annotations

import argparse
import sys

import yaml

NAMESPACE = "swiftdrop"
PART = "swiftdrop"

BACKENDS = {
    "auth-service": 8081,
    "parcel-service": 8082,
    "pricing-service": 8083,
    "merchant-service": 8084,
    "dispatch-service": 8085,
    "courier-service": 8086,
    "tracking-service": 8087,
    "notification-service": 8088,
    "reporting-service": 8090,
}
DB_SERVICES = [
    "auth-service",
    "parcel-service",
    "pricing-service",
    "merchant-service",
    "dispatch-service",
    "courier-service",
    "tracking-service",
    "notification-service",
]
RABBIT_CLIENTS = [
    "parcel-service",
    "merchant-service",
    "dispatch-service",
    "tracking-service",
    "notification-service",
]
REPORTING_TARGETS = [
    "auth-service",
    "parcel-service",
    "pricing-service",
    "merchant-service",
    "dispatch-service",
    "courier-service",
]
INTERNAL_CALLS = [
    ("merchant-service", "parcel-service"),
    ("merchant-service", "pricing-service"),
    ("pricing-service", "parcel-service"),
    ("parcel-service", "pricing-service"),
]


def policy(name: str, spec: dict) -> dict:
    return {
        "apiVersion": "networking.k8s.io/v1",
        "kind": "NetworkPolicy",
        "metadata": {
            "name": name,
            "namespace": NAMESPACE,
            "labels": {
                "app.kubernetes.io/part-of": PART,
                "app.kubernetes.io/name": name,
            },
        },
        "spec": spec,
    }


def pod(name: str) -> dict:
    return {"podSelector": {"matchLabels": {"app.kubernetes.io/name": name}}}


def ports(numbers: list[int], protocol: str = "TCP") -> list[dict]:
    return [{"protocol": protocol, "port": number} for number in numbers]


def parse_label(value: str) -> tuple[str, str]:
    key, separator, label_value = value.partition("=")
    if not separator or not key or not label_value:
        raise SystemExit(f"Expected key=value, got {value}")
    return key, label_value


def render(args: argparse.Namespace) -> list[dict]:
    ingress_key, ingress_value = parse_label(args.ingress_label)
    dns_key, dns_value = parse_label(args.dns_label)
    node_cidrs = args.node_cidr
    if not node_cidrs:
        raise SystemExit("At least one node CIDR is required")

    docs = [
        policy(
            "swiftdrop-default-deny",
            {"podSelector": {}, "policyTypes": ["Ingress", "Egress"]},
        ),
        policy(
            "swiftdrop-dns",
            {
                "podSelector": {},
                "policyTypes": ["Egress"],
                "egress": [
                    {
                        "to": [
                            {
                                "namespaceSelector": {
                                    "matchLabels": {"kubernetes.io/metadata.name": args.dns_namespace}
                                },
                                "podSelector": {"matchLabels": {dns_key: dns_value}},
                            }
                        ],
                        "ports": ports([53], "UDP") + ports([53], "TCP"),
                    }
                ],
            },
        ),
        policy(
            "swiftdrop-kubelet-probes",
            {
                "podSelector": {},
                "policyTypes": ["Ingress"],
                "ingress": [
                    {
                        "from": [{"ipBlock": {"cidr": cidr}} for cidr in node_cidrs],
                        "ports": ports([8080, *BACKENDS.values()]),
                    }
                ],
            },
        ),
    ]

    public_egress = {
        "to": [
            {
                "ipBlock": {
                    "cidr": "0.0.0.0/0",
                    "except": ["10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16"],
                }
            }
        ],
        "ports": ports([443, 5432, 80, 8443]),
    }
    for name in DB_SERVICES:
        docs.append(
            policy(
                f"swiftdrop-external-{name}",
                {
                    "podSelector": {"matchLabels": {"app.kubernetes.io/name": name}},
                    "policyTypes": ["Egress"],
                    "egress": [public_egress],
                },
            )
        )
    docs.append(
        policy(
            "swiftdrop-external-api-gateway",
            {
                "podSelector": {"matchLabels": {"app.kubernetes.io/name": "api-gateway"}},
                "policyTypes": ["Egress"],
                "egress": [
                    {
                        "to": public_egress["to"],
                        "ports": ports([443]),
                    }
                ],
            },
        )
    )

    rabbit_from = [pod(name) for name in RABBIT_CLIENTS]
    docs.append(
        policy(
            "swiftdrop-rabbitmq",
            {
                "podSelector": {"matchLabels": {"app.kubernetes.io/name": "rabbitmq"}},
                "policyTypes": ["Ingress"],
                "ingress": [{"from": rabbit_from, "ports": ports([5672])}],
            },
        )
    )
    for name in RABBIT_CLIENTS:
        docs.append(
            policy(
                f"swiftdrop-rabbit-egress-{name}",
                {
                    "podSelector": {"matchLabels": {"app.kubernetes.io/name": name}},
                    "policyTypes": ["Egress"],
                    "egress": [{"to": [pod("rabbitmq")], "ports": ports([5672])}],
                },
            )
        )

    ingress_from = {
        "namespaceSelector": {"matchLabels": {"kubernetes.io/metadata.name": args.ingress_namespace}},
        "podSelector": {"matchLabels": {ingress_key: ingress_value}},
    }
    docs.append(
        policy(
            "swiftdrop-ingress-to-edges",
            {
                "podSelector": {
                    "matchExpressions": [
                        {
                            "key": "app.kubernetes.io/name",
                            "operator": "In",
                            "values": ["frontend", "api-gateway"],
                        }
                    ]
                },
                "policyTypes": ["Ingress"],
                "ingress": [{"from": [ingress_from], "ports": ports([8080])}],
            },
        )
    )
    docs.append(
        policy(
            "swiftdrop-frontend-to-gateway",
            {
                "podSelector": {"matchLabels": {"app.kubernetes.io/name": "frontend"}},
                "policyTypes": ["Egress"],
                "egress": [{"to": [pod("api-gateway")], "ports": ports([8080])}],
            },
        )
    )
    docs.append(
        policy(
            "swiftdrop-gateway-from-frontend",
            {
                "podSelector": {"matchLabels": {"app.kubernetes.io/name": "api-gateway"}},
                "policyTypes": ["Ingress"],
                "ingress": [{"from": [pod("frontend")], "ports": ports([8080])}],
            },
        )
    )

    gateway_egress = [
        {"to": [pod(name)], "ports": ports([port])} for name, port in BACKENDS.items()
    ]
    docs.append(
        policy(
            "swiftdrop-gateway-to-backends",
            {
                "podSelector": {"matchLabels": {"app.kubernetes.io/name": "api-gateway"}},
                "policyTypes": ["Egress"],
                "egress": gateway_egress,
            },
        )
    )
    for name, port in BACKENDS.items():
        sources = [pod("api-gateway")]
        if name == "courier-service":
            sources.append(pod("dispatch-service"))
        if name in REPORTING_TARGETS:
            sources.append(pod("reporting-service"))
        for caller, target in INTERNAL_CALLS:
            if target == name:
                sources.append(pod(caller))
        docs.append(
            policy(
                f"swiftdrop-ingress-{name}",
                {
                    "podSelector": {"matchLabels": {"app.kubernetes.io/name": name}},
                    "policyTypes": ["Ingress"],
                    "ingress": [{"from": sources, "ports": ports([port])}],
                },
            )
        )
    docs.append(
        policy(
            "swiftdrop-dispatch-to-courier",
            {
                "podSelector": {"matchLabels": {"app.kubernetes.io/name": "dispatch-service"}},
                "policyTypes": ["Egress"],
                "egress": [{"to": [pod("courier-service")], "ports": ports([8086])}],
            },
        )
    )
    for caller, target in INTERNAL_CALLS:
        docs.append(
            policy(
                f"swiftdrop-call-{caller}-to-{target}",
                {
                    "podSelector": {"matchLabels": {"app.kubernetes.io/name": caller}},
                    "policyTypes": ["Egress"],
                    "egress": [{"to": [pod(target)], "ports": ports([BACKENDS[target]])}],
                },
            )
        )
    docs.append(
        policy(
            "swiftdrop-reporting-egress",
            {
                "podSelector": {"matchLabels": {"app.kubernetes.io/name": "reporting-service"}},
                "policyTypes": ["Egress"],
                "egress": [
                    {"to": [pod(name)], "ports": ports([BACKENDS[name]])} for name in REPORTING_TARGETS
                ],
            },
        )
    )
    return docs


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--ingress-namespace", required=True)
    parser.add_argument("--ingress-label", required=True)
    parser.add_argument("--dns-namespace", required=True)
    parser.add_argument("--dns-label", required=True)
    parser.add_argument("--node-cidr", action="append", required=True)
    args = parser.parse_args()
    yaml.safe_dump_all(render(args), sys.stdout, sort_keys=False)
    return 0


if __name__ == "__main__":
    sys.exit(main())
