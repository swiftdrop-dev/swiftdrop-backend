#!/usr/bin/env python3
"""Build an env file for the swiftdrop-secrets Secret. Values stay on stdout."""

from __future__ import annotations

import sys
from pathlib import Path

REQUIRED = (
    "JWT_SECRET",
    "DISPATCH_SERVICE_TOKEN",
    "GATEWAY_SERVICE_TOKEN",
    "PARCEL_OTP_HMAC_SECRET",
    "MERCHANT_WEBHOOK_ENCRYPTION_KEY",
    "GOOGLE_CLIENT_ID",
    "RABBITMQ_PASSWORD",
    "AUTH_DB_PASSWORD",
    "PARCEL_DB_PASSWORD",
    "PRICING_DB_PASSWORD",
    "MERCHANT_DB_PASSWORD",
    "MERCHANT_FLYWAY_PASSWORD",
    "DISPATCH_DB_PASSWORD",
    "DISPATCH_FLYWAY_PASSWORD",
    "COURIER_DB_PASSWORD",
    "TRACKING_DB_PASSWORD",
    "NOTIFICATION_DB_PASSWORD",
)
OPTIONAL = (
    "GEMINI_API_KEY",
    "CLOUDINARY_CLOUD_NAME",
    "CLOUDINARY_API_KEY",
    "CLOUDINARY_API_SECRET",
)


def parse_env(path: Path) -> dict[str, str]:
    values: dict[str, str] = {}
    for line in path.read_text().splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#") or "=" not in stripped:
            continue
        key, value = stripped.split("=", 1)
        values[key] = value
    return values


def main() -> int:
    if len(sys.argv) != 2:
        print("usage: render-k8s-secret-env.py ENV_FILE", file=sys.stderr)
        return 2
    source = parse_env(Path(sys.argv[1]))
    missing = [key for key in REQUIRED if not source.get(key, "").strip()]
    if missing:
        print("missing required secret keys:", file=sys.stderr)
        for key in missing:
            print(f"- {key}", file=sys.stderr)
        return 1
    rendered = {key: source[key] for key in REQUIRED}
    rendered["RABBITMQ_DEFAULT_PASS"] = source["RABBITMQ_PASSWORD"]
    for key in OPTIONAL:
        rendered[key] = source.get(key, "")
    for key, value in rendered.items():
        if "\n" in value or "\r" in value:
            print(f"{key} contains a newline and cannot be stored in an env file", file=sys.stderr)
            return 1
        sys.stdout.write(f"{key}={value}\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
