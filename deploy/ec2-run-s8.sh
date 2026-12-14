#!/bin/bash
# Semana 8 - (Re)despliegue en la EC2: RabbitMQ + ticket-service en contenedores Docker (red ticket-net).
# Uso (como root, via SSM o SSH):  bash deploy/ec2-run-s8.sh <S3_BUCKET>
# Oracle Cloud: la conexion se lee desde AWS SSM Parameter Store (nunca desde el repositorio):
#   /ticket-service/oracle-url (String), /ticket-service/oracle-user (String), /ticket-service/oracle-password (SecureString)
set -euo pipefail
BUCKET="${1:?Uso: ec2-run-s8.sh <S3_BUCKET>}"
TENANT_ID="7d1d027a-31ef-4ab0-8655-7a4df77e53bc"
API_CLIENT_ID="d6f685c4-8c7a-4ef2-812e-767acb61f223"
DATA=/opt/ticket-data
cd "$(dirname "$0")/.."
git pull --ff-only || true
mkdir -p "$DATA" && chown 1000:1000 "$DATA"

# --- Credencial interna de RabbitMQ (generada una vez, solo legible por root) ---
if [ ! -f /opt/rabbit.pass ]; then
  openssl rand -hex 16 > /opt/rabbit.pass && chmod 600 /opt/rabbit.pass
fi
RABBIT_PASS=$(cat /opt/rabbit.pass)

# --- Parametros de Oracle desde SSM (si existen) ---
getp() { aws ssm get-parameter --region us-east-1 --name "$1" ${2:-} --query Parameter.Value --output text 2>/dev/null || true; }
ORACLE_URL=$(getp /ticket-service/oracle-url)
ORACLE_USER=$(getp /ticket-service/oracle-user)
ORACLE_PASSWORD=$(getp /ticket-service/oracle-password --with-decryption)
ORACLE_ENABLED=false
[ -n "$ORACLE_URL" ] && [ -n "$ORACLE_PASSWORD" ] && ORACLE_ENABLED=true
echo "Oracle habilitado: $ORACLE_ENABLED"

docker network inspect ticket-net >/dev/null 2>&1 || docker network create ticket-net

# --- RabbitMQ en contenedor (AMQP solo dentro de la red Docker; consola 15672 publicada) ---
if ! docker ps -a --format '{{.Names}}' | grep -qx rabbitmq; then
  docker run -d --name rabbitmq --restart unless-stopped --network ticket-net \
    -p 15672:15672 \
    -e RABBITMQ_DEFAULT_USER=tickets -e RABBITMQ_DEFAULT_PASS="$RABBIT_PASS" \
    -v rabbitmq-data:/var/lib/rabbitmq \
    rabbitmq:3.13-management
fi
docker start rabbitmq >/dev/null
for i in $(seq 1 30); do docker exec rabbitmq rabbitmq-diagnostics -q ping >/dev/null 2>&1 && break; sleep 3; done
echo "RabbitMQ listo"

# --- ticket-service ---
docker build -t ticket-service:latest .
docker rm -f ticket-service 2>/dev/null || true
docker run -d --name ticket-service --restart unless-stopped --network ticket-net -p 8080:8080 \
  -v "$DATA":/data/efs \
  -e S3_BUCKET="$BUCKET" -e AWS_REGION=us-east-1 \
  -e AZURE_TENANT_ID="$TENANT_ID" -e AZURE_AUDIENCES="$API_CLIENT_ID,api://$API_CLIENT_ID" \
  -e RABBIT_HOST=rabbitmq -e RABBIT_USER=tickets -e RABBIT_PASSWORD="$RABBIT_PASS" \
  -e ORACLE_ENABLED="$ORACLE_ENABLED" -e ORACLE_URL="$ORACLE_URL" \
  -e ORACLE_USER="${ORACLE_USER:-ADMIN}" -e ORACLE_PASSWORD="$ORACLE_PASSWORD" \
  ticket-service:latest
for i in $(seq 1 40); do
  if curl -fs http://localhost:8080/actuator/health >/dev/null; then
    echo "OK: ticket-service arriba"; docker ps --format 'table {{.Names}}\t{{.Image}}\t{{.Status}}\t{{.Ports}}'
    docker exec rabbitmq rabbitmqctl list_queues name messages durable arguments 2>/dev/null || true
    docker logs ticket-service 2>&1 | grep -iE "TICKETS_COLA_S8|oracle" | tail -5 || true
    exit 0
  fi
  sleep 4
done
docker logs --tail 80 ticket-service; exit 1
