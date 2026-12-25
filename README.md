# The Blast Beast — API

![Java](https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5-6DB33F?logo=springboot&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-17-4169E1?logo=postgresql&logoColor=white)
![OpenAPI](https://img.shields.io/badge/OpenAPI-3.0-6BA539?logo=openapiinitiative&logoColor=white)

API REST del portal de noticias de heavy metal **The Blast Beast**.

## Stack

| Capa | Tecnología |
|---|---|
| Lenguaje | Java 21 |
| Framework | Spring Boot 3.5 (Web, Data JPA, Validation, Security, Actuator) |
| Base de datos | PostgreSQL + Flyway |
| Contrato | OpenAPI 3.0 con `delegatePattern` |
| Mapeo | MapStruct |
| Tests | JUnit 5, AssertJ, Mockito + Testcontainers (PostgreSQL 17) |
| Contenedores | Docker multi-stage |

## Arquitectura

**Contrato primero.** `src/main/resources/openapi/openapi.yaml` es la fuente de verdad: el
plugin de OpenAPI genera las interfaces `*ApiDelegate` y los modelos de `domain.vo`.
Los controladores solo implementan el delegate.

```
controller/   -> implementa *ApiDelegate, orquesta servicios
service/      -> reglas de negocio y transacciones
repository/   -> entidades JPA, Spring Data y búsqueda full-text nativa
mapper/       -> MapStruct: entidad -> VO
exception/    -> BusinessException + ErrorCode + ProblemDetail (RFC 9457)
properties/   -> @ConfigurationProperties tipadas y validadas
```

## API pública (M1)

| Método | Ruta | Descripción |
|---|---|---|
| GET | `/api/v1/articles` | Listado paginado con `category`, `tag`, `band`, `q`, `sort`, `page`, `size` |
| GET | `/api/v1/articles/featured` | Cinco noticias destacadas |
| GET | `/api/v1/articles/{slug}` | Detalle; `404` si no existe o es borrador, `410` si está archivado |
| GET | `/api/v1/articles/random` | Noticia publicada aleatoria para el 404 |
| GET | `/api/v1/releases?genre=&type=&page=&size=` | Lanzamientos visibles con fecha de hoy o posterior (`Europe/Madrid`), ordenados por fecha, filtrables por `genre` (slug o etiqueta del catálogo de 16 géneros), con facetas globales canónicas de género y tipo y paginación sobre los vigentes |
| GET | `/api/v1/releases/calendar.ics` | Calendario iCalendar de los lanzamientos visibles desde hoy |
| GET | `/api/v1/categories` | Categorías con número de artículos publicados |
| GET | `/api/v1/bands/{slug}` | Banda con sus noticias publicadas |
| GET | `/api/v1/search?q=` | Búsqueda full-text en español (mínimo 2 caracteres) |
| GET | `/api/v1/ping` | Estado del servicio |

`sort` acepta `latest` (por defecto), `oldest` y `relevance`. Los parámetros de filtro se
pueden combinar. El listado devuelve `content`, `page`, `size`, `totalElements`,
`totalPages`, `first` y `last`.

La búsqueda usa `plainto_tsquery('spanish', ...)` sobre la columna generada
`articles.search_vector`, con índice GIN. No hay Elasticsearch.

## API de redacción (M2)

Autenticación JWT stateless con refresco en cookie `HttpOnly`:

| Método | Ruta | Descripción |
|---|---|---|
| POST | `/api/v1/auth/login` | Email + contraseña; sin 2FA devuelve `AuthResponse` (access token en el body y refresco en cookie); con 2FA devuelve `LoginResponse` con `twoFactorRequired: true`, `challengeToken` y `challengeExpiresIn` |
| POST | `/api/v1/auth/login/2fa` | `{challengeToken, code}` con un código TOTP o de recuperación; completa el login y emite `AuthResponse` con la cookie de refresco |
| POST | `/api/v1/auth/refresh` | Rota el refresco y emite un access token nuevo |
| POST | `/api/v1/auth/logout` | Revoca el refresco y borra la cookie |
| GET | `/api/v1/auth/me` | Usuario autenticado |
| POST | `/api/v1/auth/password` | Cambia la contraseña del usuario autenticado y revoca sus sesiones |
| GET | `/api/v1/auth/2fa` | Estado 2FA (`TwoFactorStatus`: `enabled`, `pendingSetup`, `recoveryCodesRemaining`) |
| POST | `/api/v1/auth/2fa/setup` | `{password}`: genera un secreto TOTP pendiente y devuelve `{secret, otpauthUri, qrDataUrl}` |
| POST | `/api/v1/auth/2fa/enable` | `{code}`: verifica el código TOTP, activa 2FA y devuelve los códigos de recuperación en claro una sola vez |
| POST | `/api/v1/auth/2fa/disable` | `{password, code}`: desactiva 2FA tras confirmar la contraseña y un código TOTP o de recuperación |
| POST | `/api/v1/auth/2fa/recovery-codes` | `{password, code}`: regenera los códigos de recuperación y los devuelve en claro una sola vez |
| GET | `/api/v1/auth/invitations/{token}` | Invitación vigente: correo, nombre y caducidad |
| POST | `/api/v1/auth/invitations/accept` | `{token, password}`: crea el perfil `EDITOR` `ACTIVE`, devuelve `AuthResponse`, fija la cookie de refresco y audita `invitation.accept` |
| GET | `/api/v1/preview/{token}` | Previsualización pública de un artículo en cualquier estado (`Cache-Control: no-store`, `X-Robots-Tag: noindex, nofollow`); `404 PREV-001` si el token no existe o fue revocado |

El panel usa `/api/v1/admin/**` (artículos, revisiones, portada, perfiles, invitaciones,
taxonomías, radar, agenda, contactos, resumen editorial y auditoría) y
`/api/v1/admin/articles/preview`. Todo exige `Authorization: Bearer`:
`GET /api/v1/admin/categories`, `/api/v1/admin/articles/**` y `GET /api/v1/admin/dashboard`
admiten `ADMIN` y `EDITOR`, y el resto exige `ADMIN` (la auditoría y la gestión de perfiles e
invitaciones son solo de `ADMIN`). Un `EDITOR` solo ve y edita sus propios borradores,
envía sus artículos a revisión y gestiona su enlace de previsualización; consulta en solo
lectura el resto de sus piezas (en revisión, publicadas o archivadas); no programa, publica,
despublica, archiva, elimina ni genera difusión social.
`POST /api/v1/admin/articles/{id}/social-summary` (solo `ADMIN`) genera textos editables
para redes sociales; nunca publica, solo devuelve las variantes al panel.

Flujo editorial, publicación programada y auditoría (sección 6):

- `POST /api/v1/admin/articles/{id}/submit-review` (autor o `ADMIN`, solo desde `DRAFT`)
  exige contenido y portada listos (`400 ART-005`) y pasa a `IN_REVIEW`; desde otro estado
  responde `409 ART-006`. El redactor en `IN_REVIEW` queda en solo lectura (`403 AUTH-003`).
- `POST /api/v1/admin/articles/{id}/return-to-draft` (`ADMIN`, desde `IN_REVIEW`) devuelve a
  borrador y limpia la programación. `publish` admite `DRAFT`/`IN_REVIEW`; `publish`,
  `unpublish` y `archive` limpian `scheduledAt`.
- `POST /api/v1/admin/articles/{id}/schedule` (`ADMIN`) programa una fecha futura
  (`400 ART-007` si no lo es; `ART-005` si faltan requisitos; `ART-006` si el estado no es
  `DRAFT`/`IN_REVIEW`), pasa a `IN_REVIEW` y fija `submittedAt` si faltaba.
  `DELETE .../schedule` cancela la programación y deja el artículo en `IN_REVIEW`.
  `ScheduledPublishingService.publishDue()` revisa cada minuto (`PUBLISHING_CHECK_INTERVAL`,
  desactivable con `PUBLISHING_ENABLED`) y publica los vencidos fijando
  `publishedAt = scheduledAt`, limpiando `scheduledAt` y auditando `article.publish_scheduled`
  como «Sistema».
- `POST/DELETE /api/v1/admin/articles/{id}/preview-link` (administrador o autor) crea o
  regenera (`200 PreviewLinkResponse {url, createdAt}`) o revoca (`204`; `404 PREV-001` si no
  hay enlace) el enlace `{SITE_BASE_URL}/previsualizacion/{token}`. El token solo se guarda
  como SHA-256 (`articles.preview_token_hash`, único); `AdminArticleDetail.previewActive`
  indica si hay enlace activo.
- `GET /api/v1/admin/dashboard` devuelve un resumen editorial con contadores y hasta 5
  artículos por lista (`drafts`, `inReview`, `scheduled`, `missingCover`, `missingAlt`,
  `upcomingReleases`); el `EDITOR` solo ve sus artículos y los lanzamientos próximos son
  globales.
- `GET /api/v1/admin/audit` (`ADMIN`) devuelve la auditoría paginada (`page`, `size`), los
  más recientes primero: acciones de artículos, perfiles e invitaciones con instantánea del
  actor en `audit_log`.

- El access token dura 15 minutos y vive solo en memoria del navegador.
- El refresh token es opaco, se guarda hasheado y rota en cada uso. La reutilización de un
  token revocado invalida toda su familia.
- El login limita los fallos por IP y por IP + email (`AUTH_LOGIN_*`). Al superar el
  límite responde `429` con `Retry-After`. Los fallos de códigos 2FA tienen su propio bucket
  por cuenta (`2fa:<email>`), independiente de la IP y del paso 1.
- La contraseña y la verificación en dos pasos se gestionan en `/admin/cuenta`. Si se pierde
  el acceso, el script `ops/reset-admin-password.sh` del repo de despliegue restablece la
  contraseña sin correo y limpia también 2FA.
- Las imágenes se guardan en disco tras `StorageService` y se generan variantes WebP
  `thumb` (480 px) y `hero` (1600 px). La API pública expone `cover.variants` y el
  frontend elige la adecuada.
- Markdown: commonmark + tablas GFM + autolinks, saneado con la lista blanca de OWASP.
- Cada actualización guarda una revisión restaurable.

### Verificación en dos pasos (2FA)

- **TOTP estándar (RFC 6238)**: HMAC-SHA1, 6 dígitos, periodo de 30 s y ventana de ±1 paso;
  compatible con **Ente Auth** y cualquier autenticador TOTP (sin integración específica con
  Ente). El alta se hace desde la cuenta: `POST /api/v1/auth/2fa/setup` con la contraseña
  actual genera un secreto pendiente y devuelve `secret` (Base32 para introducir a mano),
  `otpauthUri` y `qrDataUrl`; `POST /api/v1/auth/2fa/enable` verifica el primer código y
  activa 2FA; `GET /api/v1/auth/2fa` expone el estado (`enabled`, `pendingSetup`,
  `recoveryCodesRemaining`).
- **Códigos de recuperación**: 10 por defecto (`TWO_FACTOR_RECOVERY_CODE_COUNT`), alfabeto
  sin caracteres ambiguos (`ABCDEFGHJKMNPQRSTUVWXYZ23456789`), formato `XXXXX-XXXXX`, de un
  solo uso y guardados como HMAC-SHA256 en `user_recovery_codes` (`used_at`). Se devuelven en
  claro una sola vez al activar o al regenerar (`POST /api/v1/auth/2fa/recovery-codes`); el
  código de recuperación se normaliza sin guiones ni espacios y en mayúsculas.
- **Login en dos pasos**: `POST /api/v1/auth/login` valida las credenciales; si la cuenta
  tiene 2FA devuelve `LoginResponse` con `twoFactorRequired: true`, `challengeToken` y
  `challengeExpiresIn` (reto JWT de 5 minutos, `TWO_FACTOR_CHALLENGE_TTL`, `purpose: "2fa"`,
  distinto de un access token) sin emitir sesión ni cookie. `POST /api/v1/auth/login/2fa`
  recibe `{challengeToken, code}` y emite `AuthResponse` con la cookie de refresco. El campo
  `code` admite espacios o guiones: si al quitar separadores son 6 dígitos se valida como
  TOTP; si no, como código de recuperación. Un código TOTP ya consumido se rechaza
  (`users.totp_last_used_step` es monótono) y un código de recuperación queda marcado como
  usado.
- **Desactivación y regeneración**: `POST /api/v1/auth/2fa/disable` y
  `POST /api/v1/auth/2fa/recovery-codes` reciben `{password, code}` (contraseña actual y un
  código TOTP o de recuperación).
- **Errores**: `AUTH-010` (reto inválido o caducado, `401`), `AUTH-011` (código incorrecto,
  `400`), `AUTH-012` (2FA ya activada, `409`), `AUTH-013` (2FA no activada, `409`),
  `AUTH-014` (setup no iniciado, `400`), `AUTH-006` (cuenta desactivada, `403`) y `AUTH-007`
  (contraseña actual incorrecta, `400`).
- **Límite de intentos**: los fallos de códigos 2FA usan un bucket separado por cuenta
  (`2fa:<email>`, independiente de la IP) con la misma ventana y límite que el login
  (`AUTH_LOGIN_WINDOW`, `AUTH_LOGIN_MAX_ATTEMPTS`). Un login de contraseña correcto no lo
  reinicia; solo se limpia al completar 2FA. Al superarlo responde `429 AUTH-009` con
  `Retry-After`. El estado vive en memoria por instancia.
- **Cifrado**: `users.totp_secret` se guarda cifrado con AES-256-GCM y los códigos de
  recuperación como HMAC-SHA256, ambos derivados de `TOTP_ENCRYPTION_KEY` (mínimo 32
  caracteres; obligatoria en producción y generada por `ops/generate-env.sh`; en `dev`/`local`
  hay una clave de desarrollo si la variable está vacía). La restricción
  `chk_users_totp_consistency` impide `totp_enabled = true` sin secreto.
- **Reset por administrador y emergencia**: `POST
  /api/v1/admin/users/{id}/two-factor/reset` (`ADMIN`) limpia el secreto y los códigos de
  recuperación, es idempotente, no permite actuar sobre el propio perfil (`USER-003`), no
  cambia la contraseña ni revoca sesiones y audita `user.two-factor.reset`. El reset de
  emergencia de contraseña (`ops/reset-admin-password.sh` / perfil `reset-password`) limpia
  también 2FA antes de guardar la contraseña nueva.
- **Auditoría**: `two-factor.enable`, `two-factor.disable`, `two-factor.recovery_codes` y
  `user.two-factor.reset`. El secreto y los códigos nunca se escriben en la auditoría.

### Perfiles, roles e invitaciones

- `ADMIN` ve y gestiona todo el panel, incluidos los perfiles de redactor, las invitaciones,
  la auditoría y el resumen editorial.
- `EDITOR` ve «Inicio», «Mis artículos» y «Cuenta»; los límites se aplican también en la
  API (`403`).
- **Invitaciones** (solo `ADMIN`): `GET/POST /api/v1/admin/users/invitations` y
  `DELETE /api/v1/admin/users/invitations/{id}`. `POST` recibe `{displayName, email}`, revoca
  las invitaciones pendientes previas del mismo correo y devuelve
  `InvitationCreatedResponse {invitation, delivery, invitationUrl?}` (`delivery`: `manual` o
  `email`). El alta directa `POST /api/v1/admin/users` se eliminó: el perfil nuevo nace al
  aceptar la invitación con su propia contraseña (12–200 caracteres) como `EDITOR` `ACTIVE`.
  El enlace dura 72 h (`INVITATION_TTL`), es de un solo uso y solo se guarda su hash
  SHA-256. Errores: `INV-001` (inexistente), `INV-002` (caducada, `410`), `INV-003` (ya
  aceptada, `410`) e `INV-004` (revocada o cerrada, `409`).
- **Envío por email opcional**: con `SPRING_MAIL_HOST` definido (y `MAIL_FROM`,
  `MAIL_FROM_NAME`, usuario y contraseña si el proveedor los pide) la API envía la invitación
  por SMTP como `multipart/alternative`: texto plano y HTML con la identidad de la marca,
  botón «Crear mi cuenta», enlace de respaldo y caducidad en hora de Madrid; nombre y URL se
  escapan en el HTML. La invitación y su auditoría se confirman antes de llamar a SMTP, con
  timeouts configurables (`MAIL_SMTP_CONNECTION_TIMEOUT`, `MAIL_SMTP_TIMEOUT`,
  `MAIL_SMTP_WRITE_TIMEOUT`). Si no hay SMTP o falla el envío, devuelve `delivery: manual`
  con la URL para compartirla a mano; la creación nunca falla por un problema de correo. El
  health de correo está desactivado para que un SMTP caído no marque `/actuator/health`
  como `DOWN`.
- Gestión de perfiles (solo `ADMIN`): `GET /api/v1/admin/users`,
  `PUT/DELETE /api/v1/admin/users/{id}`, `POST /api/v1/admin/users/{id}/password` y
  `POST /api/v1/admin/users/{id}/two-factor/reset`. `AdminUser` incluye
  `twoFactorEnabled`; el reset de 2FA responde `204`, es idempotente, no permite el propio
  perfil (`USER-003`), no cambia la contraseña ni revoca sesiones y audita
  `user.two-factor.reset`. `PUT` no cambia el rol. Errores: `USER-001` (perfil inexistente),
  `USER-002` (correo duplicado), `USER-003` (acción sobre el propio perfil), `USER-004`
  (administrador protegido), `USER-005` (perfil con artículos o revisiones) y `USER-006`
  (último administrador activo).
- `JwtAuthenticationFilter` relee el usuario en cada petición y exige `ACTIVE`: desactivar
  o eliminar un perfil invalida su access token al instante (`401 AUTH-004`). Desactivar o
  restablecer la contraseña revoca además los refresh tokens.

Detalle completo en [M2 — Redacción](./docs/03-redaccion.md).

### Difusión en redes sociales

El editor puede generar bajo demanda cuatro variantes editables (X, Facebook, Instagram y
WhatsApp) con `POST /api/v1/admin/articles/{id}/social-summary`. La API no publica en
ninguna red: devuelve los textos y el panel ofrece copiarlos o compartirlos manualmente.

- Con `AI_API_KEY`, usa un proveedor compatible con OpenAI (`AI_BASE_URL`, `AI_MODEL`,
  `AI_TIMEOUT`). Solo se envían titular, entradilla, cuerpo, categoría, bandas, etiquetas y
  URL del artículo, y solo cuando la persona editora pulsa «Generar textos».
- Sin clave o si el proveedor falla, devuelve una plantilla determinista con
  `source: template`. Si la respuesta de IA llega incompleta o no respeta los límites, se
  descarta entera y se usa la plantilla.
- Límites: X 280, Facebook 600, Instagram 800 y WhatsApp 400 caracteres. Los hashtags de
  Instagram salen de etiquetas y bandas (máximo 4).
- Los resultados de IA se cachean en memoria por artículo y versión; no se persisten.

## Radar de lanzamientos

Datos editoriales, sin sincronización automática: solo entran fechas confirmadas por la
banda, el sello o la promotora.

| Método | Ruta | Descripción |
|---|---|---|
| GET | `/api/v1/releases?genre=&type=&page=&size=` | Listado público de lanzamientos visibles con fecha de hoy o posterior, con facetas globales y paginación sobre los vigentes (sin filtro mensual); los pasados quedan solo en el panel editorial |
| GET | `/api/v1/releases/calendar.ics?months=6` | `.ics` con los lanzamientos visibles desde hoy |
| GET | `/api/v1/admin/releases?q=&month=` | Listado editorial completo |
| POST | `/api/v1/admin/releases` | Crear lanzamiento |
| PUT | `/api/v1/admin/releases/{id}` | Actualizar lanzamiento |
| DELETE | `/api/v1/admin/releases/{id}` | Eliminar lanzamiento |

El modelo guarda título, artista, banda opcional, tipo (`album`, `ep`, `single`, `live`,
`compilation`), fecha, género, sello, enlace de escucha, nota, destacado y oculto. El slug se
genera con artista, título y año; los enlaces de escucha deben empezar por `http(s)://`.
Los lanzamientos ocultos no aparecen en la API pública ni en el `.ics`. La API pública
devuelve los lanzamientos visibles con fecha de hoy o posterior en `Europe/Madrid`
(incluye el día del lanzamiento y lo retira de la tabla al día siguiente), ordenados por
fecha y título. Las facetas, `totalElements`/`totalPages` y la paginación se calculan solo
sobre esos lanzamientos vigentes; el histórico (pasados y ocultos) se conserva en
`/api/v1/admin/releases`. Acepta `genre`, `type`, `page` 0-based y `size` (50 por defecto y
máximo 100); la web los publica en la tabla de `/lanzamientos` con desplegable de género,
columna «Tipo» en la tabla y paginación, y `/radar` redirige allí. El `.ics` también parte
de hoy.

El género pertenece a un catálogo cerrado de **16 géneros** (`ReleaseGenre`): Heavy Metal,
Hard Rock, Power Metal, Metal Progresivo, Metal Sinfónico, Thrash Metal, Death Metal, Black
Metal, Doom Metal, Groove Metal, Nu Metal, MetalCore, Metal Industrial, Folk Metal, Metal
Gótico y GrindCore, cada uno con su slug estable (`heavy-metal` … `grindcore`). La API
pública acepta slug o etiqueta (sin distinguir mayúsculas ni acentos) y conserva los slugs
heredados `progressive-metal`, `symphonic-metal` y `progressive-death-metal`; las facetas
devuelven siempre el slug y la etiqueta canónicos. El panel `/admin/radar` usa un desplegable
con «Sin género» y los 16 géneros; al crear o editar, la API valida que el género exista en
el catálogo (`400 GEN-001` si no) y guarda etiqueta y slug canónicos. La web pública
`/lanzamientos` ofrece un desplegable con «Todos» por defecto y los 16 géneros, muestra el
formato en la columna «Tipo» de la tabla (sin filtro por formato) y pagina de 20 en 20.

## Agenda de conciertos

La agenda pública (`/agenda`) cubre solo metal y hard rock. Ticketmaster es opcional: sin
`TICKETMASTER_API_KEY` la API arranca igual, la sincronización se omite con estado `SKIPPED`
y el perfil `dev` mantiene los conciertos de demostración.

| Método | Ruta | Descripción |
|---|---|---|
| GET | `/api/v1/concerts?genre=&city=&band=&from=&to=` | Agenda pública paginada |
| GET | `/api/v1/concerts/facets` | Facetas de género, ciudad, banda y día |
| POST | `/api/v1/admin/concerts/sync` | Sincronización manual con Ticketmaster |
| GET | `/api/v1/admin/concerts/sync-runs?limit=` | Historial de sincronizaciones |
| GET | `/api/v1/admin/concerts?q=&hidden=&featured=&includePast=` | Listado editorial |
| PATCH | `/api/v1/admin/concerts/{id}` | Ocultar o destacar un concierto |

- La consulta envía `classificationName=Metal` y `classificationName=Hard Rock`; además,
  `ConcertSyncService` descarta en local cualquier evento cuyo género normalizado no esté en
  `TICKETMASTER_ALLOWED_GENRES`.
- El scheduler sincroniza cada 6 horas (`TICKETMASTER_SYNC_CRON`), en ventanas de 7 días y
  con 180 días de horizonte. El cliente respeta el plan gratuito (5.000 llamadas/día, 5 req/s)
  espaciando peticiones y reintentando errores transitorios.
- `/admin/agenda` permite lanzar la sincronización, consultar el último resultado y el
  historial, y ocultar o destacar conciertos. La agenda pública excluye ocultos, cancelados,
  archivados y fechas pasadas.
- La API pública no expone enlaces de compra, precios ni moneda. Si en el futuro se
  monetiza la agenda, hay que revisar los términos de Ticketmaster y su programa de
  afiliados antes de añadir enlaces.
- Los eventos se refrescan cada 6 horas; los que dejan de aparecer en la ventana se archivan
  y los pasados no se publican. Solo se almacenan datos del evento y la sala, no datos
  personales de asistentes.

## SEO técnico y sindicación (M3)

Recursos XML públicos en la raíz del dominio, servidos por la API y publicados por Caddy:

| Método | Ruta | Descripción |
|---|---|---|
| GET | `/sitemap.xml` | URLs indexables con `lastmod` e imagen `hero` |
| GET | `/robots.txt` | Rastrea el portal, bloquea `/admin` y `/api/` |
| GET | `/feed.xml` | RSS 2.0 global, últimos 30 artículos publicados |

- El sitemap incluye portada, Noticias (`/articulos`), Lanzamientos (`/lanzamientos`), agenda
  (con `lastmod` de los conciertos próximos visibles), páginas estáticas, bandas y artículos
  `PUBLISHED`; las URLs son absolutas a partir de `SITE_BASE_URL` y no incluye
  `/categorias/*`.
- El feed global incluye los últimos 30 artículos publicados de todas las categorías, con el
  HTML completo y saneado en `content:encoded`, autor, categoría y la variante `hero` en
  `media:content`. No hay feeds por categoría: Caddy responde `301` de
  `/categorias/{slug}/feed.xml` a `/feed.xml`.
- Sitemap y feed responden con `ETag` y `304 Not Modified`; `robots.txt` se genera con el
  origen público real.
- Caddy enruta estas rutas a la API antes del catch-all del frontend.

Detalle completo en [M3 — SEO técnico](./docs/04-seo.md).

## Arranque local

Requisitos: JDK 21, Maven 3.9+, PostgreSQL 17.

Los valores por defecto de `application.yml` apuntan a `jdbc:postgresql://localhost:5432/blastbeast`
con usuario y contraseña `blastbeast`.

```bash
# Solo esquema
./mvnw spring-boot:run -Dspring-boot.run.profiles=local

# Esquema + contenido de ejemplo (8 noticias, 4 categorías, bandas, etiquetas, lanzamientos y agenda demo)
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

El perfil `dev` aplica `src/main/resources/db/dev/R__seed.sql`; `local` además activa el log
SQL. En ambos, `DevMediaSeeder` asigna portadas de ejemplo desde `db/dev/media` (fotos de
Wikimedia Commons con crédito y licencia) a las noticias del seed que no tengan portada
propia. Ningún perfil de producción carga datos de ejemplo.

Credenciales del seed de desarrollo:

```
redaccion@theblastbeast.com / Redaccion2026!
```

Es un perfil `ADMIN`; los redactores (`EDITOR`) se invitan desde `/admin/redactores` y
aceptan el enlace en `/admin/invitar/{token}` eligiendo su contraseña. El admin del seed
arranca sin 2FA: se activa en `/admin/cuenta` y puede restablecerse desde `/admin/redactores`
con otro administrador o con `POST /api/v1/admin/users/{id}/two-factor/reset`.

En producción, si la tabla de usuarios está vacía, la API crea un ADMIN con
`ADMIN_EMAIL` y `ADMIN_PASSWORD`.

Para usar otra base de datos, exporta las variables antes de arrancar (Spring Boot no lee
`.env` por sí solo; el archivo sirve como plantilla y para `docker run --env-file`):

```bash
export DB_URL=jdbc:postgresql://localhost:5432/blastbeast
export DB_USER=blastbeast
export DB_PASSWORD=blastbeast
```

- API: http://localhost:8080/api/v1/ping
- Swagger UI: http://localhost:8080/swagger-ui.html
- Health: http://localhost:8080/actuator/health

Para probar el envío por SMTP en local sin salir a Internet, el `docker-compose.yml` de la
raíz incluye **Mailpit** (UI en `http://localhost:8025`, SMTP en `mailpit:1025`); `.env.example`
apunta la API a ese servicio con `SPRING_MAIL_HOST=mailpit`, puerto `1025`, sin auth ni
STARTTLS. Sin SMTP o con `SPRING_MAIL_HOST=` vacío la invitación se entrega en modo manual
(`invitationUrl`).

Flyway aplica las migraciones `V1`–`V7` en el primer arranque: 19 tablas de dominio,
`flyway_schema_history`, extensión `pg_trgm`, búsqueda full-text en español sobre
`articles.search_vector`, las cuatro categorías base que usa el editor (`V4`), la
normalización idempotente del catálogo de géneros del radar (`V5`), el flujo editorial de
la sección 6 (`V6`: estado `IN_REVIEW`, `submitted_at`, `scheduled_at`,
`preview_token_hash`, `preview_created_at`, `user_invitations` y `audit_log`) y la
verificación en dos pasos (`V7`: `users.totp_secret`, `users.totp_enabled`,
`users.totp_last_used_step`, restricción `chk_users_totp_consistency` y tabla
`user_recovery_codes`). No hay `ddl-auto: update`.

## Tests

```bash
./mvnw verify
```

**Tests unitarios** (Surefire, sin base de datos): 140 tests en 26 suites con JUnit 5,
AssertJ y Mockito sobre servicios, mappers y controladores (incluidos `ReleaseGenreTest` con
el catálogo de 16 géneros, alias y validación; `InvitationMailerTest` con 7 casos de correo:
sin SMTP, sin `JavaMailSender`, HTML + texto con escape, horario de invierno/verano,
remitente personalizado y por defecto, saludo genérico sin caducidad y fallo SMTP; y los
unitarios de 2FA: `TotpGeneratorTest` con vectores RFC 6238, Base32, ventana de tolerancia y
formato, `TwoFactorCryptoTest` con AES-256-GCM y HMAC-SHA256, `TwoFactorServiceTest`,
`QrCodeGeneratorTest`, y las ampliaciones de `JwtServiceTest`, `LoginRateLimiterTest`,
`AuthenticationServiceTest` y `PasswordResetServiceTest`).

**Tests de integración** (Failsafe, PostgreSQL real): 103 tests en 18 suites en
`src/test/java/com/theblastbeast/it` que arrancan un contenedor `postgres:17-alpine` con
Testcontainers, aplican Flyway y prueban la API completa vía HTTP: lectura pública,
autenticación y rotación de refrescos, cambio de contraseña y bloqueo por intentos, 2FA
(`TwoFactorIT`, 10 tests: alta con QR y clave manual, validaciones, login en dos pasos con
TOTP, código de recuperación de un solo uso, rate limit separado `2fa:<email>`, validaciones
del login 2FA, desactivación, regeneración de códigos y desactivación con recuperación, reset
de 2FA por administrador y limpieza de 2FA con el reset de emergencia de contraseña), CRUD
editorial con revisiones, taxonomía, medios con variantes WebP, invitaciones y perfiles de
redacción (`AdminUserIT`, 6 tests: crear y listar invitaciones, entrega manual sin SMTP,
revocación, aceptación con perfil `EDITOR` y sesión, validaciones y errores `INV-*`, filtros,
actualización, desactivación con invalidación inmediata de sesión, restablecimiento de
contraseña, guardas de borrado/desactivación y `403` de un redactor; `InvitationEmailIT`, 2
tests con `JavaMailSender` simulado: entrega `email` con enlace válido para consultar la
invitación y fallback `manual` si el SMTP falla), límites del rol `EDITOR` (`EditorRoleIT`, 4
tests), flujo editorial y publicación programada (`EditorialWorkflowIT`, 2 tests),
previsualización y auditoría (`PreviewAndAuditIT`, 2 tests), resumen editorial (`DashboardIT`,
2 tests), lanzamientos (listado público desde hoy con facetas, totales y paginación sobre
los vigentes; filtros por slug y etiqueta, alias heredados y género editorial validado; el
histórico sigue en el panel), agenda, resumen social y sitemap/robots/feed global.

**Cobertura** (JaCoCo): el build falla si la cobertura de líneas de
`com.theblastbeast.service` baja del 70 %. El informe se genera en `target/site/jacoco/`.
Cobertura actual: **94,5 % de líneas** (2352/2488) y 75,3 % de ramas (621/825). El paquete
`com.theblastbeast.service.social` se mide aparte: 88,8 % de líneas (150/169) y 54,9 % de
ramas (56/102).

> Los tests de integración necesitan Docker en marcha. En CI, `ubuntu-latest` ya lo incluye.
> Un único contenedor `postgres:17-alpine` se reutiliza durante toda la ejecución; entre
> tests se truncan las tablas, no se recrea el esquema.

## Docker

```bash
docker build -t the-blast-beast-api .
docker run --rm -p 8080:8080 --env-file .env \
  -v blastbeast-media:/app/data/media the-blast-beast-api
```

La imagen final usa `eclipse-temurin:21-jre-jammy` (glibc): `webp-imageio` necesita libc
nativa para generar las variantes WebP. En Alpine caerían a PNG. Los medios se persisten en
`/app/data/media`.

## Variables de entorno

| Variable | Obligatoria | Descripción |
|---|---|---|
| `DB_URL` | sí | JDBC de PostgreSQL |
| `DB_USER` | sí | Usuario de base de datos |
| `DB_PASSWORD` | sí | Contraseña |
| `SITE_BASE_URL` | sí | Origen público del sitio (CORS, canonical) |
| `SPRING_PROFILES_ACTIVE` | no | `dev` carga el seed; sin perfil no carga datos |
| `JWT_SECRET` | sí en producción | Clave HS256 (mínimo 32 bytes) |
| `JWT_ACCESS_TTL` / `JWT_REFRESH_TTL` | no | Duraciones ISO-8601 (`PT15M`, `P30D`) |
| `AUTH_COOKIE_SECURE` | no | `true` con HTTPS para la cookie de refresco |
| `AUTH_COOKIE_DOMAIN` | no | Dominio de la cookie (vacío = mismo host) |
| `AUTH_LOGIN_WINDOW` / `AUTH_LOGIN_MAX_ATTEMPTS` / `AUTH_LOGIN_MAX_ATTEMPTS_PER_IP` | no | Límite de intentos de login y de códigos 2FA (`PT15M`, `5`, `20`) |
| `TOTP_ENCRYPTION_KEY` | sí en producción | Clave para cifrar secretos TOTP y hashear códigos de recuperación (mínimo 32 caracteres); en `dev`/`local` hay una clave de desarrollo si está vacía |
| `TWO_FACTOR_CHALLENGE_TTL` | no | Validez del reto entre contraseña y código 2FA (`PT5M`) |
| `TWO_FACTOR_RECOVERY_CODE_COUNT` | no | Número de códigos de recuperación generados (`10`, entre 4 y 20) |
| `STORAGE_LOCAL_ROOT` | no | Directorio de medios (`./data/media` por defecto) |
| `STORAGE_PUBLIC_BASE_URL` | sí | URL pública de medios (`https://dominio/media`) |
| `ADMIN_EMAIL` / `ADMIN_PASSWORD` | no | Bootstrap del primer ADMIN si no hay usuarios |
| `INVITATION_TTL` | no | Validez de las invitaciones de redactor (`PT72H`) |
| `PUBLISHING_ENABLED` | no | Publicación automática de artículos programados (`true`) |
| `PUBLISHING_CHECK_INTERVAL` | no | Frecuencia de revisión de vencidos (`PT1M`) |
| `MAIL_FROM` | no | Dirección remitente de las invitaciones por correo (`no-reply@theblastbeast.com`) |
| `MAIL_FROM_NAME` | no | Nombre visible del remitente (`The Blast Beast`) |
| `SPRING_MAIL_HOST` | no | Servidor SMTP para invitaciones; vacío = entrega manual del enlace; en local `mailpit` |
| `SPRING_MAIL_PORT` | no | Puerto SMTP (`587` por defecto en `.env.example` y Compose; `1025` con Mailpit) |
| `SPRING_MAIL_USERNAME` / `SPRING_MAIL_PASSWORD` | no | Credenciales SMTP si el proveedor las exige |
| `SPRING_MAIL_PROPERTIES_MAIL_SMTP_AUTH` / `SPRING_MAIL_PROPERTIES_MAIL_SMTP_STARTTLS_ENABLE` | no | Autenticación y STARTTLS del SMTP (`true` por defecto; `false` con Mailpit) |
| `MAIL_SMTP_CONNECTION_TIMEOUT` / `MAIL_SMTP_TIMEOUT` / `MAIL_SMTP_WRITE_TIMEOUT` | no | Timeouts SMTP en milisegundos (5000 / 10000 / 10000) |
| `TICKETMASTER_ENABLED` | no | Activa la sincronización con Ticketmaster (`false`) |
| `TICKETMASTER_API_KEY` | no | Clave gratuita; vacía = sincronización omitida |
| `TICKETMASTER_CLASSIFICATION_NAMES` | no | Géneros de Ticketmaster (`Metal,Hard Rock`) |
| `TICKETMASTER_ALLOWED_GENRES` | no | Slugs internos aceptados (`metal,hard-rock`) |
| `AI_BASE_URL` | no | Endpoint compatible con OpenAI (`https://api.openai.com/v1`) |
| `AI_API_KEY` | no | Clave del proveedor; vacía = plantilla local sin salir del servidor |
| `AI_MODEL` | no | Modelo de chat (`gpt-4o-mini`) |
| `AI_TIMEOUT` | no | Timeout de conexión y lectura (`20s`) |

## Documentación

- [Auditoría de los repos de referencia](./docs/00-auditoria-repos.md)
- [Arquitectura, modelo de datos, API y roadmap](./docs/01-arquitectura.md)
- [M1 — Lectura pública: endpoints, seed y SEO](./docs/02-lectura-publica.md)
- [M2 — Redacción: auth, 2FA, invitaciones, flujo editorial, previsualización, auditoría, panel, CRUD, medios y revisiones](./docs/03-redaccion.md)
- [M3 — SEO técnico: sitemap, robots, RSS, JSON-LD y prerender selectivo](./docs/04-seo.md)
- [M4 — Calidad: Testcontainers, cobertura, e2e, accesibilidad y rendimiento](./docs/05-calidad.md)
- [M5 — Producción: VPS, TLS, backups, monitorización y RGPD](./docs/06-produccion.md)

## Roadmap

- [x] **M0** Fundaciones: contrato, Flyway, seguridad base, ProblemDetail, Docker, CI
- [x] **M1** Lectura pública: artículos, categorías, bandas, búsqueda full-text, seed
- [x] **M2** Redacción: JWT con refresh en cookie HttpOnly, perfiles con rol (`ADMIN`/`EDITOR`), autenticación en dos pasos (2FA) TOTP compatible con Ente Auth, invitaciones por email, flujo borrador → revisión → publicado con programación, previsualización, auditoría, resumen editorial, CRUD, medios, revisiones y difusión en redes
- [x] **M3** SEO: sitemap, robots, RSS, JSON-LD y prerender selectivo
- [x] **M4** Calidad: Testcontainers, JaCoCo, Playwright, axe AA y Lighthouse
- [ ] **M5** Producción: infraestructura, TLS, backups y monitorización implementados y
  validados en local; falta el despliegue real (VPS, dominio, SSH, proveedor SMTP con
  dominio verificado y credenciales, y datos legales)

En producción la API se ejecuta con `SPRING_PROFILES_ACTIVE=prod`, sin seed, con
`ddl-auto: validate`, Flyway activo y springdoc desactivado. El stack completo, los
secretos y el runbook están en
[`docs/06-produccion.md`](./docs/06-produccion.md).

## Licencia

MIT
