#!/bin/bash
# CDY2204 Semana 8 - Ejecutar en AWS CloudShell (usa ~/semana6.env creado en la Semana 6).
#   bash <(curl -s https://raw.githubusercontent.com/NochiWoodz/ticket-service/main/deploy/semana8-aws.sh)
set -euo pipefail
export AWS_DEFAULT_REGION=us-east-1 AWS_PAGER=""
source "$HOME/semana6.env"

echo "== 0. Tipo de instancia t3.medium (RabbitMQ + Oracle + app necesitan ~3 GB de RAM)"
TYPE=$(aws ec2 describe-instances --instance-ids "$INSTANCE_ID" --query 'Reservations[0].Instances[0].InstanceType' --output text)
if [ "$TYPE" != "t3.medium" ]; then
  aws ec2 stop-instances --instance-ids "$INSTANCE_ID" >/dev/null; aws ec2 wait instance-stopped --instance-ids "$INSTANCE_ID"
  aws ec2 modify-instance-attribute --instance-id "$INSTANCE_ID" --instance-type '{"Value":"t3.medium"}'
  echo "   $TYPE -> t3.medium"
else echo "   ya es t3.medium"; fi

echo "== 1. EC2 encendida"
STATE=$(aws ec2 describe-instances --instance-ids "$INSTANCE_ID" --query 'Reservations[0].Instances[0].State.Name' --output text)
[ "$STATE" = "running" ] || { aws ec2 start-instances --instance-ids "$INSTANCE_ID" >/dev/null; aws ec2 wait instance-running --instance-ids "$INSTANCE_ID"; echo "   esperando agente SSM..."; sleep 60; }
echo "   $INSTANCE_ID running ($EIP)"

echo "== 2. Security Group: consola de RabbitMQ (15672)"
aws ec2 authorize-security-group-ingress --group-id "$SG_ID" --protocol tcp --port 15672 --cidr 0.0.0.0/0 >/dev/null 2>&1 \
  && echo "   regla 15672 agregada" || echo "   regla 15672 ya existia"

echo "== 3. API Gateway: rutas nuevas de mensajeria (protegidas con JWT de Azure AD)"
for r in "POST /api/cola/consumir" "GET /api/cola/estado" "GET /api/cola/errores" \
         "POST /api/cola/simular-mensaje-invalido" "GET /api/cola/oracle"; do
  if aws apigatewayv2 get-routes --api-id "$API_ID" --query "Items[?RouteKey=='$r'] | length(@)" --output text | grep -q '^0$'; then
    aws apigatewayv2 create-route --api-id "$API_ID" --route-key "$r" --target "integrations/$INT_ID" \
      --authorization-type JWT --authorizer-id "$AUTH_ID" >/dev/null
    echo "   ruta creada: $r"
  else
    echo "   ruta ya existe: $r"
  fi
done
echo "   total rutas: $(aws apigatewayv2 get-routes --api-id "$API_ID" --query 'length(Items)' --output text)"

echo "== 4. Despliegue RabbitMQ + ticket-service en la EC2 (SSM)"
CMD=$(aws ssm send-command --instance-ids "$INSTANCE_ID" --document-name AWS-RunShellScript --comment "semana8" \
  --timeout-seconds 1200 \
  --parameters commands="cd /opt/ticket-service && git pull && bash deploy/ec2-run-s8.sh $BUCKET" \
  --query Command.CommandId --output text)
echo "   CommandId $CMD (esperando, ~3-6 min)..."
for i in $(seq 1 120); do
  ST=$(aws ssm get-command-invocation --command-id "$CMD" --instance-id "$INSTANCE_ID" --query Status --output text 2>/dev/null || echo Pending)
  case "$ST" in Success|Failed|Cancelled|TimedOut) break;; esac; sleep 8
done
echo "   Estado: $ST"
aws ssm get-command-invocation --command-id "$CMD" --instance-id "$INSTANCE_ID" --query StandardOutputContent --output text | tail -20
echo "CMD=\"$CMD\"" > ~/semana8-last.env
