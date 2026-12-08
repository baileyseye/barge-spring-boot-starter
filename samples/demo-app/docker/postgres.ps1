# Starts PostgreSQL with the demo target schema (empty app_users and app_orders).
$Name = if ($env:POSTGRES_CONTAINER) { $env:POSTGRES_CONTAINER } else { 'barge-postgres' }
$Port = if ($env:POSTGRES_PORT) { $env:POSTGRES_PORT } else { '5432' }
$Init = (Join-Path $PSScriptRoot 'postgres-init').Replace('\', '/')

if (docker ps -a --filter "name=^/$Name$" --format '{{.Names}}') {
  docker rm -f $Name | Out-Null
}

$DockerArgs = @(
  'run', '-d',
  '--name', $Name,
  '-p', "${Port}:5432",
  '-e', 'POSTGRES_DB=app',
  '-e', 'POSTGRES_USER=postgres',
  '-e', 'POSTGRES_PASSWORD=postgres',
  '--health-cmd', 'pg_isready -U postgres -d app',
  '--health-interval', '5s',
  '--health-timeout', '5s',
  '--health-retries', '20',
  '-v', "${Init}:/docker-entrypoint-initdb.d:ro",
  'postgres:17-alpine'
)
docker @DockerArgs | Out-Null

Write-Host 'Waiting for PostgreSQL...'
for ($i = 0; $i -lt 60; $i++) {
  $Status = docker inspect -f '{{.State.Health.Status}}' $Name 2>$null
  if ($Status -eq 'healthy') {
    Write-Host "PostgreSQL is ready: jdbc:postgresql://localhost:${Port}/app (postgres/postgres)"
    exit 0
  }
  if ($Status -eq 'unhealthy') {
    Write-Host 'PostgreSQL failed to start:' -ForegroundColor Red
    docker logs --tail 100 $Name
    exit 1
  }
  Start-Sleep -Seconds 1
}

Write-Host 'Timed out waiting for PostgreSQL:' -ForegroundColor Red
docker logs --tail 100 $Name
exit 1
