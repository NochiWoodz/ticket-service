#!/bin/bash
# Prueba end-to-end: token de Azure AD -> API Gateway -> Spring Security -> S3.
# Uso (CloudShell):  read -s -p "Secreto: " CLIENT_SECRET; export CLIENT_SECRET; echo
#                    bash <(curl -s https://raw.githubusercontent.com/NochiWoodz/ticket-service/main/deploy/semana6-test.sh)
set -uo pipefail
source "$HOME/semana6.env"
: "${CLIENT_SECRET:?Defina CLIENT_SECRET con read -s}"
TENANT_ID="7d1d027a-31ef-4ab0-8655-7a4df77e53bc"
CLIENT_ID="29849a36-e2f4-4dd3-8bc7-aa731879448e"
API_CLIENT_ID="d6f685c4-8c7a-4ef2-812e-767acb61f223"
j() { python3 -c "import sys,json;d=json.load(sys.stdin);print($1)"; }

echo "== 1. Token Azure AD (client credentials)"
TOKEN=$(curl -s -X POST "https://login.microsoftonline.com/$TENANT_ID/oauth2/v2.0/token" \
  -d grant_type=client_credentials -d client_id=$CLIENT_ID \
  --data-urlencode client_secret="$CLIENT_SECRET" -d scope="api://$API_CLIENT_ID/.default" | j "d.get('access_token') or d")
[ ${#TOKEN} -gt 100 ] || { echo "ERROR token: $TOKEN"; exit 1; }
echo "$TOKEN" | cut -d. -f2 | tr '_-' '/+' | base64 -d 2>/dev/null | python3 -c "import sys,json
s=sys.stdin.read(); s=s+'}' if not s.endswith('}') else s
d=json.loads(s); print('   iss =',d['iss']); print('   aud =',d['aud']); print('   roles =',d.get('roles'))" 2>/dev/null
H="Authorization: Bearer $TOKEN"

echo "== 2. GET /api/auth/me"; curl -s -H "$H" $API_URL/api/auth/me; echo
echo "== 3. POST /api/tickets (genera PDF y sube a S3)"
R=$(curl -s -H "$H" -H 'Content-Type: application/json' -X POST $API_URL/api/tickets \
  -d '{"eventoCodigo":"evento123","usuarioId":"usuarioX","nombreAsistente":"Juan Perez","categoria":"VIP","asiento":"A-12","estado":"VENDIDO"}')
echo "$R" | j "{k:d.get(k) for k in ['id','codigo','s3Key','version','estado']}"
ID=$(echo "$R" | j "d['id']")
echo "== 4. PUT /api/tickets/$ID (modifica y actualiza en S3)"
curl -s -H "$H" -H 'Content-Type: application/json' -X PUT $API_URL/api/tickets/$ID -d '{"categoria":"VIP Gold","precio":45000}' \
  | j "{k:d.get(k) for k in ['codigo','categoria','precio','version','s3Key']}"
echo "== 5. GET /api/tickets/$ID/descargar"
curl -s -H "$H" -o /tmp/ticket.pdf -w '   HTTP %{http_code}  %{size_download} bytes  ' $API_URL/api/tickets/$ID/descargar; head -c 4 /tmp/ticket.pdf; echo
echo "== 6. GET /api/tickets/descargar?usuarioId=usuarioX (zip)"
curl -s -H "$H" -o /tmp/t.zip -w '   HTTP %{http_code}  %{size_download} bytes\n' "$API_URL/api/tickets/descargar?usuarioId=usuarioX"
echo "== 7. Objetos en S3 (aws cli)"; aws s3 ls s3://$BUCKET --recursive
echo "== 8. GET /api/estadisticas/eventos/evento123"
curl -s -H "$H" $API_URL/api/estadisticas/eventos/evento123 | j "{k:d.get(k) for k in ['vendidos','reservados','recaudacionVentas','porcentajeOcupacion']}"
echo "== 9. DELETE /api/tickets/$ID"
curl -s -o /dev/null -w '   HTTP %{http_code}\n' -H "$H" -X DELETE $API_URL/api/tickets/$ID
echo "== 10. Historial (ELIMINADO)"
curl -s -H "$H" "$API_URL/api/historial?accion=ELIMINADO" | j "d['total']"
