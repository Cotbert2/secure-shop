#!/usr/bin/env bash
# Gateway route tests: builds the real gateway, starts stub backends and
# asserts routing from a probe container on the compose network.
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")"
export COMPOSE_FILE="$PWD/compose.yaml"
# shellcheck source=lib.sh
source ./lib.sh

teardown() { compose down --volumes --remove-orphans >/dev/null 2>&1 || true; }
trap teardown EXIT

# The shipped routes.yml keeps production-sized limits. A second gateway gets a
# copy with the rate limit lowered so a short burst is enough to trip it.
mkdir -p .generated
sed -e 's/average: 50$/average: 2/' -e 's/burst: 100$/burst: 5/' ../routes.yml > .generated/routes.limited.yml

compose up -d --build >/dev/null
wait_for_gateway
GATEWAY_URL=http://gateway-limited:8088 wait_for_gateway

# shellcheck source=cases/routes.sh
for f in ./cases/*.sh; do
  echo "$(basename "$f")"
  source "$f"
done

summary
