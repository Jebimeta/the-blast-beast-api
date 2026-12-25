# M5 - Producción: VPS, TLS, backups, monitorización y RGPD

> Estado: infraestructura implementada y validada en local (actualizado el 2026-12-25 con
> la migración `V7` de autenticación en dos pasos TOTP, la migración `V6`, las invitaciones
> por email con SMTP opcional y HTML + texto, Mailpit local y la publicación programada). El
> despliegue real y el envío real de correo quedan pendientes de VPS, dominio/DNS, acceso
> SSH, proveedor SMTP con credenciales y datos legales del titular. Este documento describe
> lo que hay construido y cómo operarlo, no un entorno ya publicado.

## Alcance

M5 convierte el proyecto en un sistema desplegable y operable: imágenes publicadas en
GHCR, TLS automático, secretos fuera del repositorio, backups con restauración probada,
monitorización con alertas, hardening del servidor y despliegue continuo por SSH.

| Pieza | Implementación | Verificación |
|---|---|---|
| Stack de producción | `docker-compose.prod.yml` | `docker compose config` en CI |
| TLS y cabeceras | Caddy + Let's Encrypt (`infra/Caddyfile.prod`) | `caddy validate` |
| Secretos | `ops/generate-env.sh` + `.env.prod` (600, gitignored) | plantilla `.env.prod.example` |
| Backups | `ops/backup.sh` + timer systemd | backup real y restauración aplicada |
| Restauración | `ops/restore-backup.sh` (verificación y `--apply`) | 10 artículos y medios restaurados |
| Monitorización | `ops/healthcheck.sh` + timer cada 2 min | ejecución contra stack real |
| Hardening | `ops/bootstrap-vps.sh` + UFW/fail2ban/SSH | documentado y validado por ShellCheck |
| CD | `.github/workflows/deploy.yml` + `ops/deploy.sh` | validación en CI; deploy manual |
| Correo saliente | Invitación HTML + texto por SMTP opcional; Mailpit en desarrollo | E2E local con Mailpit; envío real pendiente de proveedor y dominio |
| 2FA | TOTP RFC 6238 (compatible con Ente Auth) cifrado con AES-256-GCM, códigos de recuperación HMAC-SHA256, reto JWT de 5 min y reset por administrador | `TwoFactorIT` (10 ITs) y `docker compose config` |
| RGPD/LSSI | página de privacidad actualizada + checklist | pendiente de datos del titular |

Fuera de M5: newsletter pública, comentarios, CDN obligatoria y Search Console. La
verificación en Search Console se hace después del primer despliegue real.

## Topología

```
Internet
   │  80/443 (TLS)
   ▼
 Caddy  ──────────────►  web:4000   (SSR Angular)
   │                         │
   │  /api/*, /media/*       │ API_BASE_URL=http://api:8080
   │  /sitemap.xml, /robots.txt, /feed.xml
   │  (y 301 de /categorias/*/feed.xml a /feed.xml)
   │                         ▼
   └──────────────────►  api:8080
                             │
                             ▼
                          db:5432
```

- **Solo Caddy publica puertos.** PostgreSQL, la API y el SSR viven en redes internas de
  Docker y no son accesibles desde fuera del VPS.
- **Red `edge`:** Caddy, API y web. **Red `internal`:** API y PostgreSQL. La base de datos
  no tiene salida a Internet.
- **Imágenes de GHCR.** El servidor no compila: descarga `ghcr.io/jebimeta/the-blast-beast-api`
  y `...-web`, etiquetadas con `latest` y con el SHA del commit.
- **Volúmenes:** `pgdata`, `media`, `caddy_data` y `caddy_config`. Los backups no viven
  dentro de esos volúmenes.
- **Contactos de prensa:** `./docs` se monta en `/app/docs` (solo lectura) para que la API
  lea `contactos-prensa-e-imagenes.csv`. Si el checkout desplegado no incluye `docs/`, la
  vista `/admin/contactos` responde `503 PRESS-001`; el resto del portal no se ve afectado.
- **El repo de despliegue debe ser privado:** `docs/` contiene correos de prensa. El stack
  e2e de la web no usa este CSV: monta el fixture `src/test/resources/press/` de la API.

`docker-compose.prod.yml` añade límites de memoria (512 MB db/web, 768 MB API, 128 MB
Caddy), logs `json-file` rotados (10 MB × 5), healthchecks, `init: true`,
`no-new-privileges`, parada graceful de la API y `shm_size` para PostgreSQL.

## Imágenes y flujo de despliegue

### CI de cada producto

- `the-blast-beast-api/.github/workflows/api.yml`: `mvn verify` con Testcontainers,
  JaCoCo y publicación de la imagen en GHCR.
- `the-blast-beast-web/.github/workflows/web.yml`: tests, build SSR, e2e + axe +
  Lighthouse y publicación de la imagen en GHCR.
- Ambas workflows normalizan el nombre a minúsculas porque GHCR no acepta el owner
  `Jebimeta` con mayúsculas.
- Etiquetas publicadas: `latest` y `${{ github.sha }}`. El deploy usa el SHA para poder
  volver a una versión concreta.

### `SITE_BASE_URL` en la imagen web

Las páginas `/sobre`, `/contacto`, `/privacidad` y `/aviso-legal` se prerenderizan en tiempo
de build. Por eso el `SITE_BASE_URL` que recibe el `Dockerfile` como `ARG` debe ser el
dominio público, no `localhost`. La workflow web lo pasa así:

```yaml
build-args: |
  SITE_BASE_URL=${{ vars.SITE_BASE_URL || 'https://theblastbeast.com' }}
```

Si el dominio final no es `theblastbeast.com`, define la variable de repositorio
`SITE_BASE_URL` en GitHub antes de publicar la imagen. La API recibe `SITE_BASE_URL` en
tiempo de ejecución desde `.env.prod`; la web también, para el SSR y los canonical.

### Workflow de deploy

`.github/workflows/deploy.yml` tiene dos jobs:

1. **Validar** (en cada push y en manual): `docker compose config`, `caddy validate` y
   ShellCheck sobre `ops/*.sh`.
2. **Desplegar** (solo `workflow_dispatch`): entra por SSH al VPS, actualiza el repo de
   deploy, hace login en GHCR solo si hay credenciales y ejecuta
   `./ops/deploy.sh <api-tag> <web-tag>`.

Secretos necesarios en GitHub:

| Secreto | Uso |
|---|---|
| `VPS_HOST` | IP o DNS del servidor |
| `VPS_USER` | Usuario de despliegue (no root) |
| `VPS_SSH_KEY` | Clave privada SSH |
| `VPS_SSH_PORT` | Puerto SSH (opcional, 22 por defecto) |
| `GHCR_USER` | Usuario de GitHub para GHCR (solo si los paquetes son privados) |
| `GHCR_TOKEN` | PAT con `read:packages` (solo si los paquetes son privados) |

Si los paquetes de GHCR son públicos, el login no es necesario. Si son privados, el
servidor necesita `docker login ghcr.io` o las credenciales del workflow.

### `ops/deploy.sh`

Secuencia:

1. Backup previo si la base de datos está en marcha. En el primer despliegue se omite.
2. `docker compose pull api web` con los tags solicitados.
3. `docker compose up -d --remove-orphans`.
4. Espera a que API, web y Caddy estén `healthy`.
5. Smoke test: `/api/v1/ping`, `/` y `/sitemap.xml`.
6. Guarda el par `API_IMAGE_TAG`/`WEB_IMAGE_TAG` en `.deployed-images` y limpia imágenes
   de más de 7 días.

Si algo falla, vuelve al par anterior y repite healthchecks y smoke. `./ops/deploy.sh
--rollback` vuelve manualmente al par guardado. **Las migraciones Flyway son
forward-only:** un rollback de imagen no revierte el esquema. Por eso el backup previo es
obligatorio en cada actualización.

Primer despliegue:

```bash
sudo SSH_PORT=22 ./ops/bootstrap-vps.sh
# copiar la clave pública, probar SSH sin contraseña y cerrar el login por contraseña
git clone git@github.com:Jebimeta/the-blast-beast-deploy.git /opt/the-blast-beast
cd /opt/the-blast-beast
./ops/generate-env.sh
# revisar BACKUP_AGE_RECIPIENT y ALERT_WEBHOOK_URL
docker login ghcr.io          # solo si los paquetes son privados
./ops/deploy.sh latest latest
```

## Datos iniciales

Producción solo aplica `classpath:db/migration`; el seed `R__seed.sql` es exclusivo de los
perfiles `dev` y `local`. Para que el editor pueda guardar artículos desde el primer
arranque, la migración `V4__base_categories.sql` siembra las cuatro categorías base:

| Slug | Nombre | Descripción |
|---|---|---|
| `noticias` | Noticias | El Rugido de la Escena. |
| `conciertos` | Conciertos | Giras, festivales y fechas confirmadas. |
| `lanzamientos` | Lanzamientos | Discos, singles y adelantos. |
| `entrevistas` | Entrevistas | Conversaciones largas con quien hace la música. |

La migración usa `insert ... on conflict (slug) do nothing`: si una categoría ya existe, no
se sobrescribe. No hace falta crear categorías a mano ni llamar a la API antes del primer
artículo. Las bandas y etiquetas se siguen creando desde cada noticia al guardarla.

Además, `V5__normalize_release_genres.sql` normaliza de forma idempotente los géneros
heredados de los lanzamientos existentes (incluidos `progressive-metal`, `symphonic-metal`
y `progressive-death-metal`) a las 16 etiquetas y slugs canónicos del radar. En una base
nueva sin lanzamientos no modifica filas; el género editorial se valida contra el mismo
catálogo al crear o editar desde `/admin/radar`.

`V6__editorial_workflow.sql` (sección 6) añade el estado `IN_REVIEW` y las columnas
`submitted_at`, `scheduled_at`, `preview_token_hash` y `preview_created_at` a `articles`, y
crea las tablas `user_invitations` y `audit_log`. No requiere datos previos: los artículos
existentes conservan su estado y las invitaciones y la auditoría empiezan vacías. La
publicación programada se activa por defecto (`PUBLISHING_ENABLED=true`) y revisa
vencimientos cada minuto (`PUBLISHING_CHECK_INTERVAL=PT1M`); no necesita ningún dato inicial
adicional.

`V7__two_factor_auth.sql` añade la autenticación en dos pasos: columnas `totp_secret`,
`totp_enabled` (por defecto `false`), `totp_last_used_step` y la restricción
`chk_users_totp_consistency` en `users`, y la tabla `user_recovery_codes`. Con ella el
esquema queda en 19 tablas de dominio (`V1`–`V7`). No requiere datos previos: las cuentas
existentes arrancan sin 2FA y pueden activarla desde `/admin/cuenta`.

## Secretos y configuración

`.env.prod` se genera con `ops/generate-env.sh`, se crea con `umask 077` y permisos 600,
y está en `.gitignore`. `.env.prod.example` es la plantilla versionada; no contiene
secretos reales.

| Variable | Obligatoria | Notas |
|---|---|---|
| `SITE_DOMAIN` | sí | Apex sin esquema ni `www` |
| `ACME_EMAIL` | sí | Correo para Let's Encrypt |
| `SITE_BASE_URL` | sí | `https://<dominio>`; canonical, OG y origen CORS por defecto |
| `CORS_ALLOWED_ORIGINS` | no | Orígenes CORS permitidos separados por coma; vacío = `SITE_BASE_URL`; si se define sustituye al del sitio; no admite `*` |
| `ALLOWED_HOSTS` | sí | Dominio y `www` separados por coma |
| `DB_NAME`, `DB_USER`, `DB_PASSWORD` | sí | PostgreSQL interno |
| `JWT_SECRET` | sí | Mínimo 32 bytes; rotarlo invalida sesiones |
| `AUTH_COOKIE_SECURE` | sí | `true` en producción |
| `AUTH_LOGIN_WINDOW`, `AUTH_LOGIN_MAX_ATTEMPTS`, `AUTH_LOGIN_MAX_ATTEMPTS_PER_IP` | no | Ventana y límites de fallos de login (también para los códigos 2FA, con el bucket por cuenta `2fa:<email>`); 15 min, 5 y 20 por defecto |
| `TOTP_ENCRYPTION_KEY` | sí | Clave (mínimo 32 caracteres) para cifrar secretos TOTP (AES-256-GCM) y hashear códigos de recuperación (HMAC-SHA256); la genera `ops/generate-env.sh`; rotarla invalida los secretos 2FA existentes |
| `TWO_FACTOR_CHALLENGE_TTL` | no | Validez del reto JWT entre contraseña y código 2FA; `PT5M` por defecto |
| `TWO_FACTOR_RECOVERY_CODE_COUNT` | no | Número de códigos de recuperación por cuenta; `10` por defecto (entre 4 y 20) |
| `STORAGE_PUBLIC_BASE_URL` | sí | `https://<dominio>/media` |
| `PRESS_CONTACTS_CSV_PATH` | no | Ruta del CSV dentro del contenedor; por defecto `/app/docs/contactos-prensa-e-imagenes.csv` |
| `ADMIN_EMAIL`, `ADMIN_PASSWORD` | no | Bootstrap del primer ADMIN si no hay usuarios |
| `INVITATION_TTL` | no | Validez de los enlaces de invitación; `PT72H` por defecto |
| `PUBLISHING_ENABLED`, `PUBLISHING_CHECK_INTERVAL` | no | Publicación automática de artículos programados y frecuencia de comprobación; `true` y `PT1M` por defecto |
| `MAIL_FROM` | no | Dirección remitente de las invitaciones por correo; por defecto `no-reply@theblastbeast.com` |
| `MAIL_FROM_NAME` | no | Nombre visible del remitente (`The Blast Beast` por defecto) |
| `SPRING_MAIL_HOST`, `SPRING_MAIL_PORT`, `SPRING_MAIL_USERNAME`, `SPRING_MAIL_PASSWORD` | no | SMTP para enviar invitaciones por email (puerto 587 por defecto); vacío = entrega manual del enlace |
| `SPRING_MAIL_SMTP_AUTH`, `SPRING_MAIL_SMTP_STARTTLS_ENABLE` | no | Autenticación y STARTTLS del SMTP; `true` por defecto |
| `MAIL_SMTP_CONNECTION_TIMEOUT`, `MAIL_SMTP_TIMEOUT`, `MAIL_SMTP_WRITE_TIMEOUT` | no | Timeouts SMTP en milisegundos (conexión 5000, lectura 10000, escritura 10000) |
| `API_IMAGE_TAG`, `WEB_IMAGE_TAG` | no | `latest` o el SHA de cada repo; en producción, SHA |
| `BACKUP_DIR`, `BACKUP_RETENTION_DAYS` | no | 14 días por defecto |
| `BACKUP_AGE_RECIPIENT` | recomendado | Clave pública age para cifrar backups |
| `ALERT_WEBHOOK_URL` | recomendado | Slack o Discord (`/slack` al final) |

CORS:

- La API solo acepta peticiones de navegador con `Origin` en la lista. Sin
  `CORS_ALLOWED_ORIGINS` se usa `SITE_BASE_URL`; si se define, sustituye al origen del
  sitio, no se suma a él.
- Los orígenes se normalizan al arrancar (minúsculas, sin barra final y sin puerto por
  defecto). Un valor inválido o `*` impide el arranque: no se degrada a aceptar todo.
- El navegador llega a `/api/*` por el mismo origen a través de Caddy, así que en
  producción CORS no interviene en la navegación normal. La lista protege el acceso
  directo a la API desde otros orígenes y evita que un `fetch` ajeno lea la respuesta.
- El SSR llama a la API de servidor a servidor y no envía `Origin`.

Rotación:

- **JWT_SECRET:** cambia el valor y reinicia la API; todas las sesiones quedan invalidadas.
- **TOTP_ENCRYPTION_KEY:** si se rota o se pierde, los secretos TOTP cifrados con la clave
  anterior dejan de ser legibles. Cambia el valor en `.env.prod`, recrea la API y restablece
  2FA a las cuentas afectadas desde `/admin/redactores` (con otro administrador) o con
  `./ops/reset-admin-password.sh`; después cada cuenta vuelve a darla de alta en
  `/admin/cuenta`.
- **Contraseña de base de datos:** cámbiala en PostgreSQL y en `.env.prod`, y recrea los
  contenedores. No basta con reiniciar la API.
- **ADMIN_PASSWORD:** solo se usa en el bootstrap inicial. Cámbiala en `/admin/cuenta`
  o, si pierdes el acceso, con `./ops/reset-admin-password.sh`.
- **Token de GHCR:** usa un PAT con `read:packages` y caducidad; no reutilices el token
  de publicación.

### Invitaciones de redactor y correo SMTP

- Los perfiles nuevos no se crean con contraseña desde el panel: el administrador invita
  desde `/admin/redactores` y la persona invitada elige su contraseña en
  `{SITE_BASE_URL}/admin/invitar/{token}`. El enlace caduca a las 72 h
  (`INVITATION_TTL`), es de un solo uso y se puede revocar desde el panel.
- El envío por email es opcional. Si `SPRING_MAIL_HOST` está definido, la API envía por
  SMTP un mensaje `multipart/alternative` con texto plano y HTML con la identidad de la
  marca (cabecera `THE BLAST BEAST`, botón «Crear mi cuenta», enlace de respaldo y
  preheader); nombre y URL se escapan antes de entrar en el HTML. El remitente es
  `MAIL_FROM` con nombre visible `MAIL_FROM_NAME`, el asunto es «Invitación para escribir en
  The Blast Beast» y la caducidad se muestra en `Europe/Madrid` con el sufijo «(hora de
  Madrid)».
- La invitación y su auditoría se guardan y confirman en su propia transacción antes de
  hablar con SMTP; el envío se intenta después, fuera de la transacción, para no retener
  conexiones ni bloqueos de base de datos. Los timeouts SMTP evitan peticiones colgadas:
  `MAIL_SMTP_CONNECTION_TIMEOUT` (5000 ms), `MAIL_SMTP_TIMEOUT` (10000 ms) y
  `MAIL_SMTP_WRITE_TIMEOUT` (10000 ms).
- Si no hay SMTP o el envío falla, la API responde `delivery: manual` con `invitationUrl`,
  el panel muestra el enlace con botón de copiar y la creación de la invitación nunca falla
  por el correo. El health indicator de JavaMail está desactivado
  (`management.health.mail.enabled: false`): un SMTP opcional caído no marca
  `/actuator/health` como `DOWN` ni bloquea el healthcheck del despliegue.
- La contraseña de la persona invitada se valida con la misma política (12–200 caracteres)
  y la aceptación crea un perfil `EDITOR` `ACTIVE`, inicia sesión y registra
  `invitation.accept` en la auditoría.

#### Probar el correo en local con Mailpit

- `docker-compose.yml` incluye `mailpit` (`axllent/mailpit:v1.35.1`), un buzón de pruebas
  que no envía nada a Internet: SMTP en `mailpit:1025` (y `localhost:1025`), UI en
  `http://localhost:8025`.
- `.env.example` ya apunta la API a Mailpit (`SPRING_MAIL_HOST=mailpit`,
  `SPRING_MAIL_PORT=1025`, `SPRING_MAIL_SMTP_AUTH=false`,
  `SPRING_MAIL_SMTP_STARTTLS_ENABLE=false`). Con un `.env` creado desde la plantilla:
  `docker compose up -d --build`, crea una invitación en `/admin/redactores` y abre
  `http://localhost:8025` para ver el mensaje y abrir el enlace.
- Sin `.env` o con `SPRING_MAIL_HOST=` vacío la entrega vuelve a ser manual y el panel
  muestra `invitationUrl`. Mailpit solo existe en desarrollo: `docker-compose.prod.yml` no
  lo incluye.

#### Enviar correo real en producción (Brevo)

Pasos con el plan gratuito de Brevo (300 correos/día); cualquier otro proveedor SMTP sirve
cambiando host, puerto y credenciales.

1. Crea la cuenta en <https://www.brevo.com> y verifica el correo de la cuenta.
2. Autentica el dominio `theblastbeast.com` en **Senders, Domains & Dedicated IPs** y añade
   en tu DNS los registros que muestre el panel (los valores exactos los da Brevo):
   - **Brevo code**: TXT en el dominio para demostrar la propiedad.
   - **DKIM**: CNAME o TXT que publica el panel (p. ej. `mail._domainkey`).
   - **SPF**: si no tienes SPF, crea un único TXT `v=spf1 include:spf.brevo.com ~all`; si
     ya existe, añade `include:spf.brevo.com` dentro de ese mismo registro (nunca dos SPF).
   - **DMARC**: TXT `_dmarc` con `v=DMARC1; p=none; rua=mailto:dmarc@theblastbeast.com`
     (empieza en `p=none`, revisa los informes y endurece a `quarantine`/`reject`).
3. Espera a que Brevo marque el dominio como verificado (la propagación DNS puede tardar de
   minutos a horas).
4. En **SMTP & API → SMTP** copia el servidor (`smtp-relay.brevo.com`), el puerto `587`
   (STARTTLS) y el login; genera una **clave SMTP** (no la clave API) que será la
   contraseña.
5. Rellena `.env.prod` (permisos 600, nunca en git):

   ```dotenv
   MAIL_FROM=no-reply@theblastbeast.com
   MAIL_FROM_NAME=The Blast Beast
   SPRING_MAIL_HOST=smtp-relay.brevo.com
   SPRING_MAIL_PORT=587
   SPRING_MAIL_USERNAME=<login-smtp>
   SPRING_MAIL_PASSWORD=<clave-smtp>
   SPRING_MAIL_SMTP_AUTH=true
   SPRING_MAIL_SMTP_STARTTLS_ENABLE=true
   MAIL_SMTP_CONNECTION_TIMEOUT=5000
   MAIL_SMTP_TIMEOUT=10000
   MAIL_SMTP_WRITE_TIMEOUT=10000
   ```

   `MAIL_FROM` debe ser una dirección del dominio verificado. Recrea la API con el
   despliegue habitual (`./ops/deploy.sh ...`) y comprueba que arranca sano.
6. Crea una invitación de prueba en `/admin/redactores`: debe responder `delivery: email` y
   llegar el correo con el botón «Crear mi cuenta». En Gmail, «Mostrar original» debe dar
   SPF, DKIM y DMARC en `PASS`. Prueba también el enlace de aceptación y borra el perfil de
   prueba. Si algo falla, la API devuelve `delivery: manual` con el enlace y el motivo queda
   en el log (`InvitationMailer`); `/actuator/health` sigue en `UP`.

**Estado actual:** el envío SMTP real en producción está pendiente de proveedor, dominio
verificado y credenciales; no hay secretos SMTP en el repositorio. En local el circuito está
validado con Mailpit.

### Verificación en dos pasos (2FA)

- **Estándar y compatibilidad:** TOTP RFC 6238 (HMAC-SHA1, 6 dígitos, periodo de 30 s,
  ventana de ±1 paso) en URI `otpauth://` con emisor `The Blast Beast`; funciona con Ente
  Auth y cualquier aplicación TOTP. Cada perfil `ADMIN` o `EDITOR` la activa desde
  `/admin/cuenta`: confirma su contraseña, escanea el QR o introduce la clave manual y valida
  un código antes de activarla. Al activar recibe una sola vez los códigos de recuperación
  (`XXXXX-XXXXX`, 10 por defecto) que debe guardar fuera del servidor.
- **Cifrado y clave:** `users.totp_secret` se guarda cifrado con AES-256-GCM y los códigos
  de recuperación como HMAC-SHA256 en `user_recovery_codes`; ambos derivan de
  `TOTP_ENCRYPTION_KEY`. `TWO_FACTOR_CHALLENGE_TTL` (`PT5M`) fija la validez del reto y
  `TWO_FACTOR_RECOVERY_CODE_COUNT` (`10`, entre 4 y 20) el número de códigos. La clave es
  obligatoria en producción (`docker-compose.prod.yml` usa
  `${TOTP_ENCRYPTION_KEY:?...}`), mínimo 32 caracteres, y la genera `ops/generate-env.sh`
  con `openssl rand -base64 48`. Si se pierde o se rota, los secretos cifrados con la clave
  anterior quedan ilegibles y hay que restablecer 2FA a las cuentas afectadas.
- **Login en dos pasos:** con 2FA activa, `POST /api/v1/auth/login` responde
  `twoFactorRequired: true` con un `challengeToken` de 5 minutos (`purpose: "2fa"`, que no
  vale como access token) y sin cookie de sesión; `POST /api/v1/auth/login/2fa` valida el
  reto y un código TOTP o de recuperación de un solo uso. Un TOTP reutilizado o de un paso
  ya consumido se rechaza (`users.totp_last_used_step`), y el código de recuperación queda
  marcado como usado.
- **Fuerza bruta:** el paso 2 tiene un límite propio en memoria por cuenta (`2fa:<email>`,
  independiente de la IP) con la misma ventana y máximo que el login (`AUTH_LOGIN_WINDOW`,
  `AUTH_LOGIN_MAX_ATTEMPTS`). Un acierto de contraseña no lo reinicia; solo se limpia al
  completar 2FA. Al superarlo responde `429 AUTH-009` con `Retry-After`. Al ser memoria por
  instancia, un reinicio de la API lo reinicia.
- **Olvido, reset y emergencia:** un administrador puede restablecer la 2FA de otro perfil
  desde `/admin/redactores` o con `POST /api/v1/admin/users/{id}/two-factor/reset` (`204`,
  idempotente, auditado como `user.two-factor.reset`, sin cambiar la contraseña ni revocar
  sesiones y nunca sobre el propio perfil). Si se pierde el acceso de un administrador,
  `./ops/reset-admin-password.sh [email]` restablece la contraseña y además limpia 2FA y
  códigos antes de guardar la nueva contraseña. La cuenta vuelve a entrar sin 2FA y puede
  darla de alta de nuevo en `/admin/cuenta`.
- **Auditoría:** `two-factor.enable`, `two-factor.disable`, `two-factor.recovery_codes` y
  `user.two-factor.reset` quedan en `audit_log` (visibles en `/admin/auditoria`); el secreto
  y los códigos en claro no se guardan ni se auditan.
- **Alcance:** la 2FA es opcional por cuenta; el admin de bootstrap y el del seed arrancan
  sin 2FA. Activarla en una cuenta no afecta a las demás.

### Cambio y restablecimiento de contraseña

- El administrador puede cambiar su contraseña en `/admin/cuenta`. Se exige la actual, la
  nueva debe tener al menos 12 caracteres y se revocan todos los refrescos. En la misma
  página se gestiona la verificación en dos pasos (alta, códigos de recuperación,
  regeneración y desactivación).
- Si un administrador no puede entrar, `./ops/reset-admin-password.sh [email]` pide la nueva
  contraseña por consola y ejecuta la API con el perfil `reset-password`. No envía correo, no
  abre el puerto HTTP y termina al acabar. Requiere `.env.prod` y el stack desplegado.
  Además de la contraseña, limpia la 2FA y los códigos de recuperación del perfil
  (`PasswordResetService` llama a `twoFactorService.clear`).
- Un administrador puede restablecer la contraseña de un redactor desde `/admin/redactores`
  (revoca sus sesiones) sin pasar por correo, y restablecer por separado su 2FA sin cambiar
  la contraseña ni revocar sesiones.
- El login limita los fallos por IP y por IP + email, y los códigos 2FA tienen su propio
  bucket por cuenta (`2fa:<email>`). Al superar el límite responde `429` con `Retry-After`;
  los límites se guardan en memoria y se reinician al reiniciar la API.

La clave privada de age **no va al servidor**. Se guarda en el equipo del operador o en
un gestor de secretos; sin ella los backups cifrados no se pueden restaurar.

## TLS y cabeceras

`infra/Caddyfile.prod`:

- TLS automático con Let's Encrypt para el apex y `www`.
- Redirección 301 de `www.<dominio>` al apex.
- HSTS (`max-age=31536000; includeSubDomains`), `X-Content-Type-Options`,
  `Referrer-Policy`, `Permissions-Policy`, COOP, CORP y CSP.
- CSP estricta: `default-src 'self'`, `script-src 'self'` (sin scripts inline: la
  hidratación incremental y el CSS crítico inline de Beasties están desactivados en el
  build), `style-src 'self' 'unsafe-inline'` (Angular inyecta estilos),
  `img-src 'self' data: blob:`, `connect-src 'self'`.
- `upgrade-insecure-requests` solo en producción. El Caddyfile local mantiene las mismas
  cabeceras sin esa directiva porque sirve por HTTP.
- `request_body max_size 12MB`, alineado con el límite multipart de Spring.
- `X-Forwarded-For` se sobrescribe con la IP real del cliente para que el límite de login
  por IP no se pueda falsificar desde fuera.
- `respond 404` para `/actuator/*`, `/swagger-ui*` y `/v3/api-docs*`.
- Logs JSON a stdout, rotados por Docker.

El build de Angular desactiva la hidratación incremental (`withNoIncrementalHydration()`)
porque la app no usa `@defer` y así evita los scripts inline de event replay. También
desactiva el CSS crítico inline (`optimization.styles.inlineCritical: false` en
`angular.json`): Beasties (0.5.4, también 0.5.7) serializa mal las reglas `@property` de
Tailwind 4 y el CSS crítico omitía los bordes hasta la llegada de la hoja completa,
provocando un CLS de 0,231 en el detalle. La hoja completa se sirve como stylesheet normal y
render-blocking, con CLS 0, y no se emite el loader inline de Beasties, así que
`script-src 'self'` basta y no hay hash que mantener en `infra/Caddyfile` ni en
`infra/Caddyfile.prod`. Si en el futuro se activan bloques `@defer` o se reactiva
`inlineCritical`, habrá que añadir a la CSP los hashes o nonces correspondientes.

Verificación:

```bash
curl -sSI https://<dominio>/ | grep -iE 'strict-transport|content-security|permissions'
docker run --rm -e SITE_DOMAIN=example.com -e ACME_EMAIL=admin@example.com \
  -v "$PWD/infra/Caddyfile.prod:/etc/caddy/Caddyfile:ro" \
  caddy:2-alpine caddy validate --config /etc/caddy/Caddyfile
```

## Backups y restauración

### Qué genera `ops/backup.sh`

Un archivo `blast-beast-<UTC>.tar.gz` (o `.age` si hay destinatario age) con:

- `db.dump`: `pg_dump --format=custom --no-owner --no-privileges`.
- `media.tar.gz`: contenido del volumen `media`.
- `manifest.txt`: timestamp, imagen, número de ficheros de medios y recuentos de tablas
  (`articles`, `users`, `categories`, `bands`, `tags`, `media_assets`,
  `article_revisions`, `refresh_tokens`, `newsletter_subscribers`).

Además escribe un `.sha256`. El script usa un lock para evitar solapamientos, aplica
retención por días y avisa si `BACKUP_AGE_RECIPIENT` está vacío. El timer de systemd se
ejecuta a las 03:30 UTC con hasta 20 minutos de dispersión y `Persistent=true`.

### Verificación y restauración

```bash
# Solo verifica: arranca un PostgreSQL temporal, restaura el dump y compara recuentos.
./ops/restore-backup.sh /var/backups/the-blast-beast/blast-beast-<UTC>.tar.gz

# Restaura de verdad. Pide escribir RESTAURAR salvo que se pase --yes.
./ops/restore-backup.sh <archivo> --apply
./ops/restore-backup.sh <archivo> --apply --yes   # automatización
```

El modo `--apply`:

1. Para API y web.
2. Cierra conexiones, borra y recrea la base de datos.
3. Restaura el dump y reemplaza el volumen de medios.
4. Arranca API y web, espera healthchecks y comprueba `/api/v1/ping` y `/`.

La extracción del tar conserva el propietario `999:999` (usuario `app` de la imagen API),
comprobado con un volumen de prueba. Si se cambia el UID del usuario en el Dockerfile,
hay que revisar ese detalle.

### Prueba realizada

El 2026-11-11 se ejecutó el ciclo completo sobre un stack desechable con PostgreSQL real:

- Backup de 12 KB con 10 artículos, 1 usuario, 4 categorías, 7 bandas, 9 etiquetas y 1
  fichero de medios.
- Verificación en PostgreSQL temporal: todos los recuentos coinciden.
- Se introdujo deriva (`DELETE` de 5 artículos y un fichero `drift.txt`).
- `--apply` restauró los 10 artículos, eliminó `drift.txt`, conservó el medio original y
  dejó API, web y base de datos `healthy`; el smoke test respondió 200.

### RPO, RTO y copias externas

- **RPO:** hasta 24 horas con el timer diario; el deploy hace un backup adicional antes
  de cada actualización.
- **RTO:** minutos; la restauración completa se midió en menos de 2 minutos en local.
- Copia los `.tar.gz.age` fuera del VPS (almacenamiento de objetos, otro servidor o tu
  equipo). Un backup que solo vive en el mismo disco no protege ante pérdida del VPS.
- Haz una restauración de prueba al mes o al trimestre y anota el resultado.
- Los backups contienen correos, hashes de contraseña y tokens de refresco. Cifrarlos
  con age antes de sacarlos del servidor y limitar el acceso al directorio.

## Monitorización y alertas

- **Docker healthchecks:** PostgreSQL (`pg_isready`), API (`/actuator/health`), web
  (`wget` a `127.0.0.1:4000`) y Caddy (`nc` a 80/443).
- **`ops/healthcheck.sh` + timer cada 2 minutos:** API `/api/v1/ping`, portada,
  `sitemap.xml`, `robots.txt`, PostgreSQL, uso de disco (<90 %) y caducidad del
  certificado TLS (≥14 días).
- **Alertas:** `ALERT_WEBHOOK_URL` compatible con Slack; Discord acepta la misma URL con
  `/slack` al final. El script guarda estado en `/var/lib/the-blast-beast/health.state`
  para no repetir la alerta en cada ejecución y avisar cuando el servicio se recupera.
- **Logs:** `docker compose logs -f --tail=200 api web caddy`; los ficheros de Docker se
  rotan a 10 MB × 5. `journalctl -u the-blast-beast-healthcheck` para el timer.

Comandos útiles:

```bash
systemctl list-timers 'the-blast-beast-*'
systemctl status the-blast-beast-backup.timer
docker compose --env-file .env.prod -f docker-compose.prod.yml ps
./ops/healthcheck.sh
```

Se recomienda además un monitor externo (UptimeRobot, Better Stack o similar) que
compruebe `https://<dominio>/` desde fuera del VPS: el healthcheck local no detecta una
caída de la red o del proveedor.

## Hardening del VPS

`ops/bootstrap-vps.sh` (Ubuntu/Debian, como root) instala Docker, UFW, fail2ban,
unattended-upgrades, age, jq y utilidades; activa el firewall solo para SSH, 80 y 443;
configura el daemon de Docker con rotación y `live-restore`; añade swap si hay menos de
4 GB de RAM; crea `/opt/the-blast-beast` y `/var/backups/the-blast-beast`; e instala los
timers de backup y healthcheck.

El cambio de SSH **no se automatiza** para no dejar el servidor inaccesible. Hazlo a mano:

1. Copia tu clave pública a `~/.ssh/authorized_keys` del usuario de despliegue.
2. Abre una segunda sesión SSH y comprueba que entra sin contraseña.
3. Edita `/etc/ssh/sshd_config` (o un drop-in en `/etc/ssh/sshd_config.d/`):
   `PermitRootLogin no`, `PasswordAuthentication no`, `PubkeyAuthentication yes`.
4. Ejecuta `sshd -t` y solo si no hay errores reinicia `ssh`.
5. Mantén la sesión antigua abierta hasta confirmar el acceso nuevo.

Otras medidas:

- `fail2ban` con 5 intentos, 10 minutos de ventana y 1 hora de bloqueo.
- `unattended-upgrades` para parches de seguridad; reinicia cuando toque.
- Contenedores sin privilegios, `no-new-privileges`, sin socket de Docker montado y con
  la API/web ejecutándose como usuario no root.
- Caddy con `admin off`; el Caddyfile se monta en solo lectura.
- No se publican Actuator, Swagger ni el contrato OpenAPI.
- Reconstruye las imágenes con CI para recibir actualizaciones de base; `deploy.sh` limpia
  imágenes antiguas.
- Cloudflare es opcional. Si se añade, configura el origen para que solo acepte tráfico
  de Cloudflare o mantén el firewall cerrado a 80/443 salvo por sus rangos.

## RGPD, LSSI y contenido legal

Principios ya aplicados:

- **Minimización:** no hay analítica de terceros, píxeles publicitarios, botones sociales
  que rastreen ni formularios de registro de lectores.
- **Tipografías propias:** Inter y Oswald se sirven desde el mismo dominio; no hay
  peticiones a Google Fonts.
- **Cookies:** la única cookie propia es `bb_refresh`, técnica, `HttpOnly`, para la
  sesión del personal. No requiere banner de consentimiento para lectores.
- **Conservación:** logs técnicos rotados; backups 14 días; datos editoriales mientras
  el medio esté activo.
- **Seguridad:** TLS, contraseñas con BCrypt, JWT corto + refresco rotado, verificación en
  dos pasos (TOTP) opcional por cuenta con secretos cifrados y códigos de recuperación
  hasheados, backups cifrables, acceso al servidor por clave y principio de mínimo
  privilegio.

Pendiente de datos del titular antes de publicar:

| Dato | Uso |
|---|---|
| Nombre o razón social | Aviso legal y política de privacidad |
| NIF/CIF | Aviso legal |
| Domicilio | Aviso legal |
| Correo de contacto legal | Privacidad y ejercicio de derechos |
| Proveedor de hosting y país | Encargados del tratamiento |
| Proveedor de correo | Encargados del tratamiento |

Cuando estén disponibles:

1. Rellenar `LEGAL_DATA` en `the-blast-beast-web/src/app/features/static/legal-data.ts`
   (titular, NIF, domicilio y correo) y revisar `/aviso-legal`; la página ya existe, pero
   mientras falten los datos se publica con `noindex` y un aviso visible.
2. Actualizar `/privacidad` con la identidad del responsable y, si aplica, transferencias
   internacionales.
3. Enlazar el aviso legal desde el pie.
4. Revisar si el proveedor de hosting exige un contrato de encargado del tratamiento
   (DPA) y guardarlo.
5. Si se activa la newsletter, implementar doble opt-in, registro de consentimiento y
   enlace de baja antes de exponer el formulario. La tabla
   `newsletter_subscribers` existe, pero no hay endpoint público.

Derechos de las personas: acceso, rectificación, supresión, oposición, limitación y
portabilidad. El correo de contacto debe atender estas solicitudes; también se puede
reclamar ante la AEPD.

## Search Console y lanzamiento

Después del primer despliegue real:

1. Crear la propiedad de dominio en Search Console y verificarla por DNS TXT.
2. Enviar `https://<dominio>/sitemap.xml`.
3. Comprobar `robots.txt`, canonical, Open Graph y JSON-LD en la portada, un detalle,
   Noticias (`/articulos`) y Lanzamientos (`/lanzamientos`); el sitemap no debe incluir
   URLs `/categorias/*` y `/categorias/*/feed.xml` debe responder `301` a `/feed.xml`.
4. Revisar que las URLs prerenderizadas (`/sobre`, `/contacto`, `/privacidad`,
   `/aviso-legal`) llevan el dominio correcto, no `localhost`.
5. Solicitar indexación de la portada, Noticias (`/articulos`), Lanzamientos
   (`/lanzamientos`) y Agenda (`/agenda`).
6. Configurar el monitor externo y el webhook de alertas.
7. Ejecutar un backup manual y una restauración de prueba en el VPS real.
8. Revisar los logs de Caddy y de la API tras las primeras visitas.

## Runbook rápido

```bash
# Estado general
docker compose --env-file .env.prod -f docker-compose.prod.yml ps
docker compose --env-file .env.prod -f docker-compose.prod.yml logs -f --tail=200 api web caddy

# Backup manual y verificación
./ops/backup.sh
./ops/restore-backup.sh /var/backups/the-blast-beast/<archivo>.tar.gz

# Restauración real (destructiva)
./ops/restore-backup.sh /var/backups/the-blast-beast/<archivo>.tar.gz --apply

# Desplegar un par concreto o volver al último par correcto
./ops/deploy.sh <sha-api> <sha-web>
./ops/deploy.sh --rollback

# Restablecer la contraseña de un administrador (limpia también su 2FA)
./ops/reset-admin-password.sh [email]

# Restablecer la 2FA de un perfil: desde /admin/redactores o con
# POST /api/v1/admin/users/{id}/two-factor/reset (sesión de otro administrador)

# Healthcheck y timers
./ops/healthcheck.sh
systemctl list-timers 'the-blast-beast-*'

# Certificado y cabeceras
curl -sSI https://<dominio>/ | grep -iE 'strict-transport|content-security'
echo | openssl s_client -servername <dominio> -connect <dominio>:443 2>/dev/null \
  | openssl x509 -noout -enddate
```

## Pendiente para cerrar M5

- [ ] VPS contratado y accesible por SSH con clave.
- [ ] Dominio y DNS apuntando al VPS; `www` configurado.
- [ ] Paquetes de GHCR públicos o `docker login ghcr.io` en el servidor.
- [ ] `.env.prod` generado con el dominio real y `BACKUP_AGE_RECIPIENT` configurado.
- [ ] `SITE_BASE_URL` de GitHub Actions ajustado si el dominio no es `theblastbeast.com`.
- [ ] Primer despliegue y verificación de TLS, sitemap (con `/lanzamientos` y sin
      `/categorias/*`), robots, feed global (y `301` de `/categorias/*/feed.xml`) y las
      cuatro categorías base.
- [ ] Backup real + restauración de prueba en el VPS.
- [ ] Monitor externo y webhook de alertas.
- [ ] Datos legales del titular en `LEGAL_DATA` y revisión de `/aviso-legal`.
- [ ] Search Console verificada y sitemap enviado.
