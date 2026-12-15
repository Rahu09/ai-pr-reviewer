#!/usr/bin/env bash
# Deploys one image tag on this server and waits until the app is healthy.
# A rollback is the same command with an older tag (deployments.log lists them).
#   bash deploy.sh v0.4.0
set -euo pipefail
cd "$(dirname "$0")"

tag="${1:-}"
if [[ ! "$tag" =~ ^[A-Za-z0-9_][A-Za-z0-9._-]{0,127}$ ]]; then
	echo "usage: bash deploy.sh <image-tag>" >&2
	exit 2
fi
# Only versions that became healthy are in the log, so this is always something you can go back to.
touch deployments.log
previous="$(tail -n 1 deployments.log | cut -d ' ' -f 2)"

# Pull before anything stops: if the tag doesn't exist, the running version is not touched.
IMAGE_TAG="$tag" docker compose pull --quiet app

# Remember the tag, so a reboot or a plain "docker compose up -d" keeps this version. Written through a variable
# and not "sed -i", which would replace the file; .env keeps its owner and its mode 600.
env_file="$(grep -v '^IMAGE_TAG=' .env)"
printf '%s\nIMAGE_TAG=%s\n' "$env_file" "$tag" > .env

# The old app gets stop_grace_period to finish or release its reviews; then the new one starts and runs Flyway.
if ! docker compose up -d --quiet-pull --wait --wait-timeout 240; then
	docker compose logs --tail 80 app >&2 || true
	echo "Version $tag did not become healthy. Roll back with: bash deploy.sh ${previous:-<older tag>}" >&2
	exit 1
fi
echo "$(date -u +%FT%TZ) $tag" >> deployments.log
docker compose exec -T caddy caddy reload --config /etc/caddy/Caddyfile

# Old app images are ~600 MB each. Any tag can be pulled again from the registry.
docker image prune -af --filter "until=336h" > /dev/null
echo "Deployed $tag (before: ${previous:-none})"
