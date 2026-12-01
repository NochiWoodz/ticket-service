#!/bin/bash
# (Re)construye y ejecuta el contenedor en la EC2. Uso: sudo bash deploy/ec2-run.sh <S3_BUCKET>
set -euo pipefail
BUCKET="${1:?Uso: ec2-run.sh <S3_BUCKET>}"
TENANT_ID="7d1d027a-31ef-4ab0-8655-7a4df77e53bc"
API_CLIENT_ID="d6f685c4-8c7a-4ef2-812e-767acb61f223"
cd "$(dirname "$0")/.."
git pull --ff-only || true
docker build -t ticket-service:latest .
docker rm -f ticket-service 2>/dev/null || true
mkdir -p /opt/ticket-data && chown 1000:1000 /opt/ticket-data
docker run -d --name ticket-service --restart unless-stopped -p 8080:8080 \
  -v /opt/ticket-data:/data/efs \
  -e S3_BUCKET="$BUCKET" -e AWS_REGION=us-east-1 \
  -e AZURE_TENANT_ID="$TENANT_ID" \
  -e AZURE_AUDIENCES="$API_CLIENT_ID,api://$API_CLIENT_ID" \
  ticket-service:latest
for i in $(seq 1 30); do
  curl -fs http://localhost:8080/actuator/health && { echo; echo "OK: contenedor arriba"; exit 0; }
  sleep 4
done
docker logs --tail 80 ticket-service; exit 1
