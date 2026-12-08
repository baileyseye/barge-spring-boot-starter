#!/usr/bin/env bash
# Starts PostgreSQL with the demo target schema (empty app_users and app_orders).
set -euo pipefail

cd "$(dirname "$0")"

NAME="${POSTGRES_CONTAINER:-barge-postgres}"
PORT="${POSTGRES_PORT:-5432}"

docker rm -f "$NAME" >/dev/null 2>&1 || true

docker run -d \
  --name "$NAME" \
  -p "${PORT}:5432" \
  -e POSTGRES_DB=app \
  -e POSTGRES_USER=postgres \
  -e POSTGRES_PASSWORD=postgres \
  --health-cmd "pg_isready -U postgres -d app" \
  --health-interval 5s \
  --health-timeout 5s \
  --health-retries 20 \
  -v "$PWD/postgres-init:/docker-entrypoint-initdb.d:ro" \
  postgres:17-alpine >/dev/null

echo "Waiting for PostgreSQL..."
for ((i = 0; i < 60; i++)); do
  status="$(docker inspect -f '{{.State.Health.Status}}' "$NAME" 2>/dev/null || echo starting)"
  if [ "$status" = "healthy" ]; then
    echo "PostgreSQL is ready: jdbc:postgresql://localhost:${PORT}/app (postgres/postgres)"
    exit 0
  fi
  if [ "$status" = "unhealthy" ]; then
    echo "PostgreSQL failed to start:" >&2
    docker logs --tail 100 "$NAME" >&2
    exit 1
  fi
  sleep 1
done

echo "Timed out waiting for PostgreSQL:" >&2
docker logs --tail 100 "$NAME" >&2
exit 1
