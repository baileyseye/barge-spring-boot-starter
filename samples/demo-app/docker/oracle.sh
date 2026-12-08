#!/usr/bin/env bash
# Starts Oracle Database Free 23 with the demo source schema (100 users, 1000 orders).
set -euo pipefail

cd "$(dirname "$0")"

NAME="${ORACLE_CONTAINER:-barge-oracle}"
PORT="${ORACLE_PORT:-1521}"

docker rm -f "$NAME" >/dev/null 2>&1 || true

docker run -d \
  --name "$NAME" \
  -p "${PORT}:1521" \
  -e ORACLE_PASSWORD=oracle \
  -e APP_USER=app \
  -e APP_USER_PASSWORD=secret \
  --health-cmd healthcheck.sh \
  --health-interval 10s \
  --health-timeout 5s \
  --health-retries 40 \
  -v "$PWD/oracle-init:/container-entrypoint-initdb.d:ro" \
  gvenzl/oracle-free:23-slim >/dev/null

echo "Oracle Database Free is starting; the first run can take 1-3 minutes..."
for ((i = 0; i < 220; i++)); do
  status="$(docker inspect -f '{{.State.Health.Status}}' "$NAME" 2>/dev/null || echo starting)"
  if [ "$status" = "healthy" ]; then
    echo "Oracle Database Free is ready: jdbc:oracle:thin:@//localhost:${PORT}/FREEPDB1 (app/secret, schema APP)"
    exit 0
  fi
  if [ "$status" = "unhealthy" ]; then
    echo "Oracle Database Free failed to start:" >&2
    docker logs --tail 100 "$NAME" >&2
    exit 1
  fi
  sleep 2
done

echo "Timed out waiting for Oracle Database Free:" >&2
docker logs --tail 100 "$NAME" >&2
exit 1
