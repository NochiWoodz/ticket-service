# Guion del video — CDY2204 Semana 6 (Teams, 7–9 minutos)

> Antes de grabar: Learner Lab encendido (punto verde), EC2 `ticket-service-semana6` en ejecución,
> Postman con la colección "CDY2204 S6" y el `clientSecret` cargado. Si el lab se reinició, el contenedor
> arranca solo (`--restart unless-stopped`) y la Elastic IP no cambia.
> Pestañas abiertas: portal de Azure (tenant duocsantiago), consola de API Gateway, S3 y GitHub.

| Min | Qué mostrar | Qué decir (idea) | Criterio |
|---|---|---|---|
| 0:00–0:45 | Diagrama de arquitectura (documento, sección 3) | El caso, y el flujo Postman → Azure AD → API Gateway → EC2/Docker → S3; defensa en profundidad | — |
| 0:45–2:00 | Azure: `ticket-service-api` (Client ID, URI `api://…`), Manifiesto (`requestedAccessTokenVersion: 2`, rol `Tickets.ReadWrite`), `ticket-service-postman` → Permisos de API (concedido) | Azure AD es el IdaaS: emite JWT v2 firmados; el cliente usa client credentials y recibe el rol | IdaaS |
| 2:00–3:30 | API Gateway → Rutas (todas con "JWT Auth"), Autorización (emisor y audiencias), Integraciones (Elastic IP:8080) | Todos los endpoints registrados; el autorizador valida firma, emisor y audiencia antes de llegar al backend | API GW + integración |
| 3:30–4:15 | Postman: "Sin token → 401" y "Token inválido → 401"; luego "Obtener token" (pestaña Test Results 4/4) | Sin token el Gateway corta la llamada; con token de Azure AD pasa | Integración |
| 4:15–4:45 | Postman: "Quién soy" | Spring Security valida de nuevo el JWT y ve el rol `ROLE_Tickets.ReadWrite`. Mostrar `SecurityConfig.java` en GitHub | Spring Security |
| 4:45–6:30 | Postman, en orden: generar ticket (201 + s3Key), subir a S3, descargar PDF (*Send and Download*) y ZIP por usuario, modificar (versión 2), estadísticas, eliminar (204) | Cada endpoint del caso, siempre pasando por el API Gateway con el token | Endpoints |
| 6:30–7:15 | Consola S3: `evento123/usuarioX/` con *Mostrar versiones* | Organización por evento/usuario, versionado y marcador de eliminación | S3 |
| 7:15–8:00 | EC2 (instancia + Elastic IP), `Dockerfile` en GitHub y Actions en verde (incluye `docker build`) | Contenedor Docker en EC2, imagen multi-stage con usuario sin privilegios | Docker |
| 8:00–8:45 | Runner de Postman: 52/52 pruebas | Cierre y mejoras (scopes en el Gateway, VPC Link, cerrar el 8080) | — |

**Si el token vence (60 min):** vuelve a ejecutar "Obtener token Azure AD".
**Si cambió algo en AWS:** `bash <(curl -s https://raw.githubusercontent.com/NochiWoodz/ticket-service/main/deploy/semana6-aws.sh)` es idempotente (relee `~/semana6.env`).
