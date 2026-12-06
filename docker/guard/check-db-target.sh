#!/bin/sh
# Refuses to let the compose stack boot against a Neon database unless the
# operator opts in with SWIFTDROP_ALLOW_NEON=true. Every database host and URL
# the services will receive is passed in here; only variable names are printed,
# never values (URLs can carry credentials).
set -eu

allow="$(printf '%s' "${SWIFTDROP_ALLOW_NEON:-false}" | tr '[:upper:]' '[:lower:]')"
hits=""
checked=0
for name in $(env | sed -n 's/^\([A-Z0-9_]*\(_DB_URL\|PGHOST\)\)=.*/\1/p' | sort -u); do
  checked=$((checked + 1))
  value="$(printenv "$name" || true)"
  case "$(printf '%s' "$value" | tr '[:upper:]' '[:lower:]')" in
    *neon.tech*) hits="$hits $name" ;;
  esac
done

if [ "$checked" -eq 0 ]; then
  echo "db-target-guard: no database settings were passed to the guard; refusing to start." >&2
  exit 1
fi

if [ -n "$hits" ]; then
  if [ "$allow" = "true" ]; then
    echo "db-target-guard: WARNING: Neon database selected explicitly (SWIFTDROP_ALLOW_NEON=true):$hits"
    exit 0
  fi
  echo "db-target-guard: REFUSING TO START. These settings point at Neon:$hits" >&2
  echo "db-target-guard: the stack defaults to the local postgres container. A .env file next to" >&2
  echo "db-target-guard: docker-compose.yml is loaded automatically; check it, or use" >&2
  echo "db-target-guard: 'docker compose --env-file <local env> up'. To use Neon on purpose, set" >&2
  echo "db-target-guard: SWIFTDROP_ALLOW_NEON=true and pass the Neon env file with --env-file." >&2
  exit 1
fi

echo "db-target-guard: OK, $checked database settings checked, none point at Neon."
