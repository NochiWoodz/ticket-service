#!/bin/bash
# =============================================================================
# CDY2204 Semana 6 - Aprovisionamiento AWS (ejecutar en AWS CloudShell, us-east-1)
#   bash <(curl -s https://raw.githubusercontent.com/NochiWoodz/ticket-service/main/deploy/semana6-aws.sh)
#
# Crea: bucket S3 (privado, versionado, cifrado) + Security Group + EC2 con Docker
#       (construye y ejecuta la imagen del repo) + Elastic IP + API Gateway HTTP API
#       con autorizador JWT de Azure AD y TODOS los endpoints registrados.
# =============================================================================
set -euo pipefail
export AWS_DEFAULT_REGION=us-east-1
export AWS_PAGER=""

# ---- Azure AD (IdaaS): valores publicos de la App registration ----
TENANT_ID="7d1d027a-31ef-4ab0-8655-7a4df77e53bc"
API_CLIENT_ID="d6f685c4-8c7a-4ef2-812e-767acb61f223"
ISSUER="https://login.microsoftonline.com/${TENANT_ID}/v2.0"

ENV_FILE="$HOME/semana6.env"
[ -f "$ENV_FILE" ] && source "$ENV_FILE"
save() { echo "$1=\"$2\"" >> "$ENV_FILE"; export "$1=$2"; }

echo "========== 1. S3 =========="
if [ -z "${BUCKET:-}" ]; then
  save BUCKET "tickets-eventos-semana6-$(date +%s)"
  aws s3api create-bucket --bucket "$BUCKET" >/dev/null
  aws s3api put-public-access-block --bucket "$BUCKET" --public-access-block-configuration \
    BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true
  aws s3api put-bucket-versioning --bucket "$BUCKET" --versioning-configuration Status=Enabled
  aws s3api put-bucket-encryption --bucket "$BUCKET" --server-side-encryption-configuration \
    '{"Rules":[{"ApplyServerSideEncryptionByDefault":{"SSEAlgorithm":"AES256"}}]}'
fi
echo "Bucket: $BUCKET"

echo "========== 2. Security Group =========="
VPC_ID=$(aws ec2 describe-vpcs --filters Name=isDefault,Values=true --query 'Vpcs[0].VpcId' --output text)
if [ -z "${SG_ID:-}" ]; then
  save SG_ID "$(aws ec2 create-security-group --group-name ticket-service-s6-sg \
      --description "ticket-service semana 6" --vpc-id "$VPC_ID" --query GroupId --output text)"
  aws ec2 authorize-security-group-ingress --group-id "$SG_ID" --protocol tcp --port 22   --cidr 0.0.0.0/0 >/dev/null
  aws ec2 authorize-security-group-ingress --group-id "$SG_ID" --protocol tcp --port 8080 --cidr 0.0.0.0/0 >/dev/null
fi
echo "Security Group: $SG_ID"

echo "========== 3. EC2 con Docker =========="
if [ -z "${INSTANCE_ID:-}" ]; then
  cat > /tmp/user-data.sh <<EOF
#!/bin/bash
set -x
dnf install -y docker git
systemctl enable --now docker
usermod -aG docker ec2-user
mkdir -p /opt/ticket-data && chown 1000:1000 /opt/ticket-data
git clone https://github.com/NochiWoodz/ticket-service.git /opt/ticket-service
cd /opt/ticket-service
docker build -t ticket-service:latest .
docker run -d --name ticket-service --restart unless-stopped -p 8080:8080 \\
  -v /opt/ticket-data:/data/efs \\
  -e S3_BUCKET=${BUCKET} -e AWS_REGION=us-east-1 \\
  -e AZURE_TENANT_ID=${TENANT_ID} \\
  -e AZURE_AUDIENCES=${API_CLIENT_ID},api://${API_CLIENT_ID} \\
  ticket-service:latest
EOF
  AMI_ID=$(aws ssm get-parameters --names /aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-x86_64 \
      --query 'Parameters[0].Value' --output text)
  save INSTANCE_ID "$(aws ec2 run-instances --image-id "$AMI_ID" --instance-type t3.small \
      --key-name vockey --security-group-ids "$SG_ID" \
      --iam-instance-profile Name=LabInstanceProfile \
      --metadata-options HttpTokens=required,HttpPutResponseHopLimit=2 \
      --block-device-mappings 'DeviceName=/dev/xvda,Ebs={VolumeSize=16,VolumeType=gp3}' \
      --user-data file:///tmp/user-data.sh \
      --tag-specifications 'ResourceType=instance,Tags=[{Key=Name,Value=ticket-service-semana6}]' \
      --query 'Instances[0].InstanceId' --output text)"
fi
aws ec2 wait instance-running --instance-ids "$INSTANCE_ID"
echo "Instancia: $INSTANCE_ID"

echo "========== 4. Elastic IP (IP fija para el API Gateway) =========="
if [ -z "${EIP:-}" ]; then
  ALLOC_ID=$(aws ec2 allocate-address --domain vpc --query AllocationId --output text)
  save ALLOC_ID "$ALLOC_ID"
  aws ec2 associate-address --instance-id "$INSTANCE_ID" --allocation-id "$ALLOC_ID" >/dev/null
  save EIP "$(aws ec2 describe-addresses --allocation-ids "$ALLOC_ID" --query 'Addresses[0].PublicIp' --output text)"
fi
echo "Elastic IP: $EIP"

echo "========== 5. API Gateway (HTTP API) + autorizador JWT Azure AD =========="
if [ -z "${API_ID:-}" ]; then
  save API_ID "$(aws apigatewayv2 create-api --name ticket-service-gateway --protocol-type HTTP \
      --cors-configuration 'AllowOrigins=*,AllowMethods=GET,POST,PUT,DELETE,OPTIONS,AllowHeaders=authorization,content-type' \
      --query ApiId --output text)"
  save AUTH_ID "$(aws apigatewayv2 create-authorizer --api-id "$API_ID" --name azure-ad-jwt \
      --authorizer-type JWT --identity-source '$request.header.Authorization' \
      --jwt-configuration "Audience=${API_CLIENT_ID},api://${API_CLIENT_ID},Issuer=${ISSUER}" \
      --query AuthorizerId --output text)"
  # Integracion unica hacia la EC2; se reenvia el mismo path del request
  save INT_ID "$(aws apigatewayv2 create-integration --api-id "$API_ID" --integration-type HTTP_PROXY \
      --integration-method ANY --integration-uri "http://${EIP}:8080" --payload-format-version 1.0 \
      --request-parameters 'overwrite:path=$request.path' --query IntegrationId --output text)"

  # Endpoints protegidos (JWT obligatorio)
  ROUTES=(
    "POST /api/tickets"
    "GET /api/tickets"
    "GET /api/tickets/{id}"
    "PUT /api/tickets/{id}"
    "DELETE /api/tickets/{id}"
    "POST /api/tickets/{id}/subir"
    "POST /api/tickets/subir-pendientes"
    "GET /api/tickets/{id}/descargar"
    "GET /api/tickets/descargar"
    "GET /api/estadisticas/eventos"
    "GET /api/estadisticas/eventos/{codigo}"
    "GET /api/historial"
    "GET /api/eventos"
    "POST /api/eventos"
    "GET /api/eventos/{codigo}"
    "GET /api/almacenamiento/efs/estado"
    "GET /api/almacenamiento/efs/archivos"
    "GET /api/almacenamiento/s3/archivos"
    "GET /api/auth/me"
  )
  for r in "${ROUTES[@]}"; do
    aws apigatewayv2 create-route --api-id "$API_ID" --route-key "$r" --target "integrations/$INT_ID" \
      --authorization-type JWT --authorizer-id "$AUTH_ID" >/dev/null
    echo "  ruta protegida: $r"
  done
  # Health check publico (monitoreo)
  aws apigatewayv2 create-route --api-id "$API_ID" --route-key "GET /actuator/health" \
    --target "integrations/$INT_ID" >/dev/null
  echo "  ruta publica:   GET /actuator/health"

  aws apigatewayv2 create-stage --api-id "$API_ID" --stage-name '$default' --auto-deploy >/dev/null
fi
API_URL="https://${API_ID}.execute-api.us-east-1.amazonaws.com"
save API_URL "$API_URL"

cat <<RESUMEN

==================== RESUMEN SEMANA 6 ====================
S3_BUCKET     = $BUCKET
EC2           = $INSTANCE_ID   (IP fija $EIP)
Backend       = http://$EIP:8080   (Docker; tarda ~5 min en construir la imagen)
API Gateway   = $API_URL
Autorizador   = JWT  issuer=$ISSUER
                     audience=$API_CLIENT_ID, api://$API_CLIENT_ID
Token Postman = POST https://login.microsoftonline.com/$TENANT_ID/oauth2/v2.0/token
                grant_type=client_credentials  scope=api://$API_CLIENT_ID/.default
==========================================================
(valores guardados en $ENV_FILE)
RESUMEN
