# Starts Oracle Database Free 23 with the demo source schema (100 users, 1000 orders).
$Name = if ($env:ORACLE_CONTAINER) { $env:ORACLE_CONTAINER } else { 'barge-oracle' }
$Port = if ($env:ORACLE_PORT) { $env:ORACLE_PORT } else { '1521' }
$Init = (Join-Path $PSScriptRoot 'oracle-init').Replace('\', '/')

if (docker ps -a --filter "name=^/$Name$" --format '{{.Names}}') {
  docker rm -f $Name | Out-Null
}

$DockerArgs = @(
  'run', '-d',
  '--name', $Name,
  '-p', "${Port}:1521",
  '-e', 'ORACLE_PASSWORD=oracle',
  '-e', 'APP_USER=app',
  '-e', 'APP_USER_PASSWORD=secret',
  '--health-cmd', 'healthcheck.sh',
  '--health-interval', '10s',
  '--health-timeout', '5s',
  '--health-retries', '40',
  '-v', "${Init}:/container-entrypoint-initdb.d:ro",
  'gvenzl/oracle-free:23-slim'
)
docker @DockerArgs | Out-Null

Write-Host 'Oracle Database Free is starting; the first run can take 1-3 minutes...'
for ($i = 0; $i -lt 180; $i++) {
  $Status = docker inspect -f '{{.State.Health.Status}}' $Name 2>$null
  if ($Status -eq 'healthy') {
    Write-Host "Oracle Database Free is ready: jdbc:oracle:thin:@//localhost:${Port}/FREEPDB1 (app/secret, schema APP)"
    exit 0
  }
  if ($Status -eq 'unhealthy') {
    Write-Host 'Oracle Database Free failed to start:' -ForegroundColor Red
    docker logs --tail 100 $Name
    exit 1
  }
  Start-Sleep -Seconds 2
}

Write-Host 'Timed out waiting for Oracle Database Free:' -ForegroundColor Red
docker logs --tail 100 $Name
exit 1
