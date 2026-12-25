# M2 — Redacción

> Estado: actualizado el 2026-12-25. Este documento describe lo que hay construido, no lo
> que se planea.

## Alcance

La redacción puede entrar en un panel privado y publicar sin tocar SQL: crear y editar
noticias en Markdown, subir la portada propia de cada una, clasificarlas con su categoría
(etiqueta interna y visual, no sección pública), bandas y etiquetas, consultar el historial
de versiones y mover cada pieza entre borrador, revisión, publicado y archivado.

La sección 6 del mensaje de recomendaciones añade:

- **Invitaciones por email** para dar de alta redactores sin que el administrador escriba su
  contraseña. Sin SMTP configurado (o si falla el envío) la API devuelve el enlace para
  compartirlo manualmente.
- **Flujo editorial** borrador → revisión → publicado, con **publicación programada** y
  **enlace de previsualización** privado.
- **Registro de auditoría** de las acciones de la redacción y del sistema.
- Un **resumen editorial** (dashboard) con borradores pendientes, artículos en revisión,
  programados, sin portada, sin texto alternativo y lanzamientos próximos.

El panel tiene dos roles: `ADMIN` (administrador) ve y gestiona todo el panel, invita y
gestiona perfiles de redactor, programa o devuelve artículos a borrador y consulta la
auditoría; `EDITOR` (redactor) redacta sus propios borradores, los envía a revisión, gestiona
el enlace de previsualización de sus artículos y consulta en solo lectura el resto de sus
piezas (en revisión, publicadas o archivadas), además de su resumen editorial limitado a sus
artículos.

Además, la redacción y la administración cuentan con **verificación en dos pasos (2FA)**
basada en TOTP estándar (RFC 6238), compatible con Ente Auth y cualquier aplicación TOTP:
alta desde `/admin/cuenta` con QR y clave manual, códigos de recuperación de un solo uso,
login en dos pasos, reset por un administrador y limpieza con el restablecimiento de
emergencia de contraseña.

Fuera de M2: RSS, sitemap, prerender y despliegue en producción.

## Modelo de datos añadido

```
users ──< refresh_tokens
  │  ├──< user_invitations (created_by)
  │  ├──< user_recovery_codes
  │  └──< audit_log (actor_id nullable)
  │
  └──< articles >── media_assets (cover_media_id)
             │
             └──< article_revisions

media_assets ──< media_assets (parent_id: original -> thumb / hero)
```

- `users`: `password_hash`, `role` (`ADMIN | EDITOR`), `status` (`ACTIVE | DISABLED`),
  timestamps y, desde `V7__two_factor_auth.sql`, `totp_secret` (secreto TOTP cifrado con
  AES-256-GCM), `totp_enabled` (`false` por defecto) y `totp_last_used_step` (último paso
  TOTP consumido para impedir la reutilización), con la restricción
  `chk_users_totp_consistency` (`not totp_enabled or totp_secret is not null`). Las altas se
  hacen por invitación (`user_invitations`).
- `refresh_tokens`: solo se guarda el hash SHA-256; `family_id` permite revocar toda la
  cadena cuando se detecta reutilización.
- `media_assets`: almacena únicamente portadas de artículos. El original y sus variantes
  comparten tabla; las variantes apuntan al original con `parent_id`. No hay biblioteca
  compartida ni endpoint que liste medios.
- `article_revisions`: copia inmutable del contenido antes de cada actualización.
- `articles.cover_media_id`: portada obligatoria para publicar. Al reemplazarla o quitarla
  se borran el original y sus variantes; al eliminar el artículo se limpia también su
  portada si ya no está referenciada.
- `articles`: nuevo estado `IN_REVIEW` y columnas `submitted_at` (último envío a revisión),
  `scheduled_at` (publicación programada), `preview_token_hash` (SHA-256 único del token de
  previsualización) y `preview_created_at` (`V6__editorial_workflow.sql`).
- `user_invitations`: `email`, `display_name`, `token_hash` (SHA-256; el token en claro
  nunca se guarda), `expires_at` (72 h por defecto), `accepted_at`, `revoked_at`,
  `created_by` (FK `users`) y timestamps. Un enlace solo puede aceptarse una vez.
- `user_recovery_codes` (`V7__two_factor_auth.sql`): `user_id` (FK `users`, `on delete
  cascade`), `code_hash` (HMAC-SHA256 con la clave de 2FA; el código en claro nunca se
  guarda), `used_at` (marca de un solo uso) y `created_at`, con índice por `user_id` y
  restricción única `(user_id, code_hash)`. Al regenerar los códigos o limpiar 2FA se borran
  los anteriores del usuario.
- `audit_log`: `actor_id` (FK nullable `users`, `on delete set null`), `actor_name`
  (instantánea del nombre en el momento de la acción), `action`, `entity_type`, `entity_id`,
  `summary` y `created_at`. La auditoría sobrevive al borrado del usuario.

## Autenticación

| Método | Ruta | Descripción |
|---|---|---|
| POST | `/api/v1/auth/login` | Email + contraseña; devuelve `AuthResponse` con access token y fija la cookie de refresco, o `LoginResponse` con `twoFactorRequired`, `challengeToken` y `challengeExpiresIn` si la cuenta tiene 2FA |
| POST | `/api/v1/auth/login/2fa` | `{challengeToken, code}`: completa el login con un código TOTP o de recuperación y devuelve `AuthResponse` con la cookie de refresco |
| POST | `/api/v1/auth/refresh` | Rota el refresco y devuelve un access token nuevo |
| POST | `/api/v1/auth/logout` | Revoca el refresco y borra la cookie |
| GET | `/api/v1/auth/me` | Usuario autenticado |
| POST | `/api/v1/auth/password` | Cambia la contraseña y revoca las sesiones abiertas |
| GET | `/api/v1/auth/2fa` | Estado 2FA: `enabled`, `pendingSetup` y `recoveryCodesRemaining` |
| POST | `/api/v1/auth/2fa/setup` | `{password}`: inicia el alta y devuelve `{secret, otpauthUri, qrDataUrl}` |
| POST | `/api/v1/auth/2fa/enable` | `{code}`: verifica el primer TOTP, activa 2FA y devuelve los códigos de recuperación en claro una sola vez |
| POST | `/api/v1/auth/2fa/disable` | `{password, code}`: desactiva 2FA y borra los códigos |
| POST | `/api/v1/auth/2fa/recovery-codes` | `{password, code}`: regenera los códigos de recuperación y los devuelve en claro una sola vez |
| GET | `/api/v1/auth/invitations/{token}` | Invitación vigente: correo, nombre y caducidad |
| POST | `/api/v1/auth/invitations/accept` | `{token, password}`: crea el perfil `EDITOR` `ACTIVE`, devuelve `AuthResponse`, fija la cookie de refresco y audita `invitation.accept` con el nuevo usuario como actor |

Diseño:

- **Access token JWT HS256** de 15 minutos, guardado solo en memoria del navegador
  (`Authorization: Bearer`). Nunca en `localStorage`.
- **Refresh token opaco** de 48 bytes aleatorios en cookie `bb_refresh`: `HttpOnly`,
  `SameSite=Lax`, `Path=/api/v1/auth`, `Secure` configurable y `Max-Age` de 30 días.
- En cada refresco se revoca el token usado y se emite otro. Si llega un token ya revocado,
  se revoca **toda la familia** (`family_id`) y se responde `401 REFRESH_TOKEN_INVALID`.
- El backend es stateless: `SessionCreationPolicy.STATELESS`, sin formulario ni Basic.
- Contraseñas con BCrypt.
- **Login en dos pasos**: si la cuenta tiene 2FA activada, el login con contraseña correcta
  no emite sesión: devuelve un reto JWT de corta duración (5 minutos por defecto,
  `TWO_FACTOR_CHALLENGE_TTL`) con `purpose: "2fa"`, distinto del `purpose: "access"` del
  access token; el reto solo sirve en `POST /api/v1/auth/login/2fa` y nunca se acepta como
  Bearer. El segundo paso canjea el reto y un código TOTP o de recuperación por la sesión.
- El login limita los fallos por IP y por IP + email (`AUTH_LOGIN_*`). Al superar el
  límite responde `429` con `Retry-After`. Los fallos de códigos 2FA se cuentan aparte por
  cuenta (`2fa:<email>`), con la misma ventana y límite; ver
  [Verificación en dos pasos (2FA)](#verificación-en-dos-pasos-2fa).
- Cambiar la contraseña exige la actual, aplica una longitud mínima de 12 caracteres y
  revoca todos los refrescos del usuario. La sesión en memoria del navegador se limpia y
  se vuelve al login.
- `JwtAuthenticationFilter` no confía ciegamente en el JWT: en cada petición relee el
  usuario por su id, exige `User::isActive` y construye el `UserPrincipal` con el rol actual
  de la base de datos. Si el perfil se desactiva o elimina, su access token deja de valer al
  instante (`401 AUTH-004`); un cambio de rol surte efecto en la siguiente petición.
- **Invitaciones**: token aleatorio de 32 bytes (solo se guarda su SHA-256), validez de
  72 h (`INVITATION_TTL`), un solo uso y bloqueo pesimista al aceptar para impedir dobles
  altas simultáneas. La contraseña elegida al aceptar cumple la misma política que el resto
  (12–200 caracteres). El enlace apunta a `{SITE_BASE_URL}/admin/invitar/{token}`. Errores:
  `404 INV-001` (no existe), `410 INV-002` (caducada), `410 INV-003` (ya aceptada) y
  `409 INV-004` (revocada o cerrada porque ya existe una cuenta con ese correo).

### Bootstrap del primer usuario

Si la tabla `users` está vacía y existen `ADMIN_EMAIL` + `ADMIN_PASSWORD`, la API crea un
ADMIN al arrancar. En `dev`/`local` el seed ya crea:

```
redaccion@theblastbeast.com / Redaccion2026!
```

Son credenciales de desarrollo: cámbialas o usa bootstrap en producción. El admin del seed
arranca sin 2FA; se activa desde `/admin/cuenta`.

### Verificación en dos pasos (2FA)

- **TOTP estándar (RFC 6238)**: HMAC-SHA1, 6 dígitos, periodo de 30 s y ventana de tolerancia
  de ±1 paso. La URI `otpauth://totp/The%20Blast%20Beast:<email>` declara `issuer=The Blast
  Beast`, `algorithm=SHA1`, `digits=6` y `period=30`; es compatible con **Ente Auth** y
  cualquier autenticador TOTP, sin integración específica con Ente. El QR se genera como PNG
  en data URL.
- **Alta** (usuario autenticado, desde `/admin/cuenta`):
  1. `POST /api/v1/auth/2fa/setup` con `{password}` comprueba la contraseña actual
     (`400 AUTH-007` si no coincide), genera un secreto aleatorio en Base32, lo guarda
     cifrado como pendiente (`totp_enabled = false`), borra códigos de recuperación previos
     y devuelve `TwoFactorSetupResponse {secret, otpauthUri, qrDataUrl}`. Si 2FA ya está
     activada responde `409 AUTH-012`.
  2. `POST /api/v1/auth/2fa/enable` con `{code}` exige un setup pendiente (`400 AUTH-014` si
     no se ha iniciado), valida el código TOTP, marca `totp_enabled = true`, guarda el paso
     consumido y devuelve `TwoFactorRecoveryCodesResponse {recoveryCodes, remaining}` en
     claro una sola vez. Audita `two-factor.enable`.
- **Códigos de recuperación**: `TWO_FACTOR_RECOVERY_CODE_COUNT` (10 por defecto, entre 4 y
  20), alfabeto sin caracteres ambiguos `ABCDEFGHJKMNPQRSTUVWXYZ23456789`, formato
  `XXXXX-XXXXX`, guardados como HMAC-SHA256. Se aceptan sin guiones ni espacios y sin
  distinguir mayúsculas (se normalizan) y se consumen al usarse (`used_at`). Al activar o
  regenerar se sustituyen todos. `GET /api/v1/auth/2fa` devuelve `TwoFactorStatus {enabled,
  pendingSetup, recoveryCodesRemaining}`.
- **Login en dos pasos**: `POST /api/v1/auth/login` valida email y contraseña. Si la cuenta
  tiene 2FA activada no emite sesión ni cookie: devuelve `LoginResponse` con
  `twoFactorRequired: true`, `challengeToken` y `challengeExpiresIn`. El reto es un JWT
  firmado de 5 minutos (`TWO_FACTOR_CHALLENGE_TTL`) con `purpose: "2fa"`, el id y el email del
  usuario, que no sirve como access token (`purpose: "access"`). `POST
  /api/v1/auth/login/2fa` recibe `{challengeToken, code}`: valida el reto (`401 AUTH-010` si
  es inválido, caducado o de otro propósito), bloquea la fila del usuario con
  `findByIdForUpdate` (`PESSIMISTIC_WRITE`) para serializar intentos, exige cuenta `ACTIVE`
  (`403 AUTH-006`) y 2FA activada (`401 AUTH-010` si se desactivó entretanto), verifica el
  código y emite `AuthResponse` con access token y cookie de refresco. El campo `code` admite
  espacios o guiones: si al quitarlos son 6 dígitos se valida como TOTP; en cualquier otro
  caso se busca como código de recuperación. Un TOTP ya usado o de un paso anterior o igual
  al último consumido se rechaza (`400 AUTH-011`), y un código de recuperación ya usado
  también (`400 AUTH-011`).
- **Desactivación y regeneración** (usuario autenticado): `POST /api/v1/auth/2fa/disable` y
  `POST /api/v1/auth/2fa/recovery-codes` reciben `{password, code}`: comprueban la contraseña
  actual (`400 AUTH-007`), exigen 2FA activada (`409 AUTH-013`) y un código TOTP o de
  recuperación válido (`400 AUTH-011`). Desactivar limpia secreto, `totp_enabled`,
  `totp_last_used_step` y códigos (audita `two-factor.disable`); regenerar borra los códigos
  anteriores y devuelve los nuevos en claro una sola vez (audita `two-factor.recovery_codes`).
- **Errores propios**: `AUTH-010` reto inválido o caducado (`401`), `AUTH-011` código
  incorrecto (`400`, para no disparar el refresco automático en endpoints autenticados),
  `AUTH-012` 2FA ya activada (`409`), `AUTH-013` 2FA no activada (`409`) y `AUTH-014` setup
  no iniciado (`400`). Se suman `AUTH-006` (cuenta desactivada, `403`) y `AUTH-007`
  (contraseña actual incorrecta, `400`).
- **Límite de intentos**: además de los buckets de login por IP y por IP + email, los fallos
  de códigos 2FA (`AUTH-011`) se cuentan en un bucket separado por cuenta (`2fa:<email>`,
  independiente de la IP) con la misma ventana y límite (`AUTH_LOGIN_WINDOW`,
  `AUTH_LOGIN_MAX_ATTEMPTS`). Un paso 1 correcto limpia los fallos de contraseña pero no el
  bucket de 2FA; solo se limpia al completar 2FA. Al superar el límite, `POST
  /api/v1/auth/login/2fa` responde `429 AUTH-009` con `Retry-After` antes de validar el
  código. El estado vive en memoria por instancia.
- **Cifrado y clave**: `TwoFactorCrypto` deriva la clave de `TOTP_ENCRYPTION_KEY`
  (`blastbeast.two-factor.encryption-key`, mínimo 32 caracteres; obligatoria en producción y
  con valor de desarrollo en `dev`/`local` si está vacía). Los secretos se cifran con
  AES-256-GCM con IV aleatorio y los códigos de recuperación se hashean con HMAC-SHA256; el
  material en claro nunca se guarda ni se escribe en logs o auditoría.
- **Reset por administrador**: `POST /api/v1/admin/users/{id}/two-factor/reset` (solo
  `ADMIN`) limpia secreto, `totp_enabled`, `totp_last_used_step` y códigos de recuperación del
  perfil indicado. Responde `204`, es idempotente, no permite actuar sobre el propio perfil
  (`400 USER-003`), no cambia la contraseña ni revoca sesiones y audita
  `user.two-factor.reset`. La cuenta afectada vuelve a entrar sin 2FA y puede darla de alta
  de nuevo.
- **Break-glass**: `PasswordResetService` (perfil `reset-password` /
  `ops/reset-admin-password.sh`) llama a `twoFactorService.clear(user)` antes de guardar la
  contraseña nueva: el restablecimiento de emergencia limpia también 2FA y códigos.
- **Auditoría**: `two-factor.enable`, `two-factor.disable`, `two-factor.recovery_codes` y
  `user.two-factor.reset` en `audit_log`, con el usuario como actor (el reset administrativo,
  con el administrador que lo ejecuta).

### Cambio y restablecimiento de contraseña

- En el panel, `/admin/cuenta` permite cambiar la contraseña con la actual. Al guardar se
  revocan los refrescos y se cierra la sesión.
- Si el administrador no puede entrar, el script `ops/reset-admin-password.sh` del repo de
  despliegue pide la nueva contraseña por consola y arranca la API con el perfil
  `reset-password`. No envía correo ni abre el puerto HTTP. Además de cambiar la contraseña,
  limpia la verificación en dos pasos y los códigos de recuperación del perfil, para que sea
  un mecanismo de emergencia completo si se pierde el autenticador.
- El perfil `reset-password` se ejecuta como tarea de mantenimiento y termina con código 0
  si el cambio fue correcto. No se activa sobre la API en marcha: es un proceso aparte que
  se conecta a la misma base de datos.

## Perfiles y roles

| Rol | Qué puede hacer |
|---|---|
| `ADMIN` | Ve y gestiona todo el panel: artículos de cualquier autor (crear, editar, enviar a revisión, devolver a borrador, programar o cancelar programación, publicar, despublicar, archivar, eliminar, portada, revisiones, previsualización y difusión social), invitar y gestionar perfiles de redacción, taxonomías, radar, agenda, contactos, resumen editorial y auditoría |
| `EDITOR` | Crea y edita sus propios borradores (contenido, clasificación, portada, revisiones y vista previa Markdown), los envía a revisión y gestiona el enlace de previsualización de sus artículos; consulta en solo lectura sus artículos en revisión, publicados o archivados y su resumen editorial limitado a sus piezas (los lanzamientos próximos son globales). No ve artículos de otros, no programa, publica, despublica, archiva, elimina ni genera difusión social, y no accede a perfiles, invitaciones, taxonomías (salvo el catálogo de categorías), radar, agenda, contactos ni auditoría |

### Gestión de perfiles e invitaciones

Todos los endpoints exigen `Authorization: Bearer` y rol `ADMIN`; un `EDITOR` recibe `403`.
La protección por rol está en `SecurityConfig` (`/api/v1/admin/users/**` exige `ADMIN`),
mientras que `AdminUserService` e `InvitationService` asumen que quien llama es
administrador.

| Método | Ruta | Descripción |
|---|---|---|
| GET | `/api/v1/admin/users` | Listado paginado (`page`, `size` máx. 50, por defecto 20; `q` sobre nombre o correo; `role`; `status`), ordenado por nombre; cada `AdminUser` incluye `twoFactorEnabled` |
| PUT | `/api/v1/admin/users/{id}` | Actualiza nombre, correo y estado (`ACTIVE`/`DISABLED`); el rol no se cambia por API |
| POST | `/api/v1/admin/users/{id}/password` | Restablece la contraseña (12–200 caracteres) y revoca los refresh tokens del perfil |
| POST | `/api/v1/admin/users/{id}/two-factor/reset` | Limpia la 2FA y los códigos de recuperación del perfil (`204`, idempotente); no cambia la contraseña ni revoca sesiones |
| DELETE | `/api/v1/admin/users/{id}` | Elimina un perfil sin contenido asociado |
| GET | `/api/v1/admin/users/invitations` | Invitaciones pendientes no caducadas, ordenadas de más reciente a más antigua |
| POST | `/api/v1/admin/users/invitations` | Crea una invitación `{displayName, email}`; revoca las pendientes anteriores del mismo correo; devuelve `InvitationCreatedResponse {invitation, delivery, invitationUrl?}` (`delivery`: `manual` o `email`) |
| DELETE | `/api/v1/admin/users/invitations/{id}` | Revoca una invitación pendiente (`204`; idempotente si ya estaba revocada) |

El alta directa `POST /api/v1/admin/users` se eliminó: los perfiles nuevos entran siempre
aceptando una invitación y eligen su propia contraseña.

Reglas y errores:

- La invitación valida nombre (2–120) y correo único sin distinguir mayúsculas; si ya existe
  un perfil con ese correo responde `409 USER-002`. El correo se normaliza a minúsculas.
- Al crear una invitación se revocan las pendientes previas del mismo correo. El listado
  administrativo solo muestra pendientes no caducadas.
- El **envío por email es opcional**: `spring-boot-starter-mail` envía por SMTP solo si
  existe `spring.mail.host` (por ejemplo `SPRING_MAIL_HOST`). El correo va en
  `multipart/alternative` con texto plano y HTML con la identidad de la marca (cabecera
  `THE BLAST BEAST`, botón «Crear mi cuenta» y enlace de respaldo); nombre y URL se escapan
  antes de entrar en el HTML. El remitente es `MAIL_FROM` con el nombre visible
  `MAIL_FROM_NAME` (`The Blast Beast` por defecto), el asunto es «Invitación para escribir
  en The Blast Beast» y la caducidad se muestra en `Europe/Madrid` con el sufijo «(hora de
  Madrid)». Si el nombre viene vacío se usa un saludo genérico y si falta la caducidad se
  omite la frase. Los timeouts SMTP se configuran con `MAIL_SMTP_CONNECTION_TIMEOUT`,
  `MAIL_SMTP_TIMEOUT` y `MAIL_SMTP_WRITE_TIMEOUT`.
- La invitación y su auditoría se guardan y confirman en su propia transacción antes de
  hablar con el servidor SMTP: un correo lento o caído no retiene conexiones ni bloqueos de
  base de datos. Si no hay SMTP o falla el envío, la respuesta es `delivery: manual` con
  `invitationUrl` y el enlace se registra en el log; la UI permite copiarlo. La creación
  nunca falla por un problema de correo. El health indicator de correo está desactivado
  (`management.health.mail.enabled: false`): un SMTP opcional caído no marca
  `/actuator/health` como `DOWN`.
- Aceptar una invitación crea un `EDITOR` `ACTIVE` (nunca `ADMIN`), audita
  `invitation.accept` con el nuevo usuario como actor y devuelve sesión como el login.
- Desactivar un perfil revoca todos sus refresh tokens; además su access token deja de
  valer en la siguiente petición porque `JwtAuthenticationFilter` exige `ACTIVE`.
- Un administrador no puede desactivar ni eliminar su propio perfil (`USER-003`), ni
  restablecerse su propia 2FA por esta vía (`USER-003`).
- `POST /api/v1/admin/users/{id}/two-factor/reset` limpia secreto, `totp_enabled`,
  `totp_last_used_step` y códigos de recuperación, es idempotente, no toca la contraseña ni
  revoca sesiones y audita `user.two-factor.reset`. Perfil inexistente: `404 USER-001`.
- Los perfiles `ADMIN` no se pueden eliminar (`USER-004`).
- Un perfil con artículos como autor o revisiones como editor no se puede eliminar
  (`USER-005`): el administrador debe borrar antes esos artículos.
- No se puede desactivar al último administrador activo (`USER-006`).
- Perfil inexistente: `USER-001`; correo duplicado: `USER-002`; invitación inexistente:
  `INV-001`; caducada: `INV-002`; ya aceptada: `INV-003`; revocada o cerrada: `INV-004`.

## Endpoints de redacción

Todos exigen `Authorization: Bearer` y responden `401` si falta el token o no es válido y
`403` si el rol o el perfil no permiten la operación.

| Método | Ruta | Rol | Descripción |
|---|---|---|---|
| GET | `/api/v1/admin/articles` | ADMIN / EDITOR | Listado con `status`, `q`, `page`, `size`; el `EDITOR` solo ve sus propios artículos |
| POST | `/api/v1/admin/articles` | ADMIN / EDITOR | Crear borrador (el autor es el usuario autenticado) |
| POST | `/api/v1/admin/articles/preview` | ADMIN / EDITOR | Renderizar y sanear Markdown |
| GET | `/api/v1/admin/articles/{id}` | ADMIN / EDITOR | Detalle con Markdown; el `EDITOR` solo ve sus artículos |
| PUT | `/api/v1/admin/articles/{id}` | ADMIN / EDITOR | Actualizar y guardar revisión; el `EDITOR` solo sus borradores |
| DELETE | `/api/v1/admin/articles/{id}` | ADMIN | Eliminar |
| POST | `/api/v1/admin/articles/{id}/submit-review` | ADMIN / EDITOR | Enviar a revisión un borrador (autor o administrador); exige contenido y portada listos |
| POST | `/api/v1/admin/articles/{id}/return-to-draft` | ADMIN | Devolver a borrador un artículo en revisión y limpiar la programación |
| POST | `/api/v1/admin/articles/{id}/schedule` | ADMIN | Programar publicación futura (`scheduledAt`); pasa a `IN_REVIEW` y exige contenido y portada |
| DELETE | `/api/v1/admin/articles/{id}/schedule` | ADMIN | Cancelar la programación; el artículo sigue en `IN_REVIEW` |
| POST/DELETE | `/api/v1/admin/articles/{id}/preview-link` | ADMIN / EDITOR | Crear o regenerar (`200 PreviewLinkResponse {url, createdAt}`) o revocar (`204`) el enlace de previsualización (administrador o autor) |
| POST | `/api/v1/admin/articles/{id}/publish` | ADMIN | Publicar (desde `DRAFT` o `IN_REVIEW`) y limpiar programación |
| POST | `/api/v1/admin/articles/{id}/unpublish` | ADMIN | Volver a borrador y limpiar programación |
| POST | `/api/v1/admin/articles/{id}/archive` | ADMIN | Archivar y limpiar programación |
| POST | `/api/v1/admin/articles/{id}/social-summary` | ADMIN | Generar textos editables para redes |
| GET | `/api/v1/admin/articles/{id}/revisions` | ADMIN / EDITOR | Historial de versiones (el `EDITOR`, solo de sus artículos) |
| POST | `/api/v1/admin/articles/{id}/revisions/{revisionId}/restore` | ADMIN / EDITOR | Restaurar versión (el `EDITOR`, solo en sus borradores) |
| PUT/PATCH/DELETE | `/api/v1/admin/articles/{id}/cover` | ADMIN / EDITOR | Subir o reemplazar la portada (multipart, máx. 10 MB), editar alt y crédito o quitarla; el `EDITOR`, solo en sus borradores |
| GET | `/api/v1/admin/dashboard` | ADMIN / EDITOR | Resumen editorial: contadores y hasta 5 artículos por lista; el `EDITOR` solo ve sus artículos y los lanzamientos próximos globales |
| GET | `/api/v1/admin/audit` | ADMIN | Registro de auditoría paginado (`page`, `size`), los más recientes primero |
| GET | `/api/v1/admin/categories` | ADMIN / EDITOR | Listar categorías (con `articleCount`); el editor lo usa para el desplegable |
| POST | `/api/v1/admin/categories` | ADMIN | Crear categoría |
| PUT/DELETE | `/api/v1/admin/categories/{id}` | ADMIN | Editar y borrar |
| GET/POST | `/api/v1/admin/bands` | ADMIN | Listar y crear |
| PUT/DELETE | `/api/v1/admin/bands/{id}` | ADMIN | Editar y borrar |
| GET/POST | `/api/v1/admin/tags` | ADMIN | Listar y crear |
| PUT/DELETE | `/api/v1/admin/tags/{id}` | ADMIN | Editar y borrar |
| GET | `/api/v1/admin/press-contacts` | ADMIN | CSV de contactos de prensa e imagen |
| CRUD | `/api/v1/admin/releases…` | ADMIN | Radar de lanzamientos (ver README de la API) |
| CRUD / sync | `/api/v1/admin/concerts…` | ADMIN | Agenda editorial y sincronización con Ticketmaster |
| CRUD + invitaciones | `/api/v1/admin/users…` | ADMIN | Perfiles e invitaciones de redacción (ver arriba); `POST /admin/users` ya no existe |

Endpoint público de previsualización (sin autenticación):

| Método | Ruta | Descripción |
|---|---|---|
| GET | `/api/v1/preview/{token}` | Devuelve `ArticleDetail` del artículo enlazado aunque sea borrador, esté en revisión o archivado, con `Cache-Control: no-store` y `X-Robots-Tag: noindex, nofollow`; token inválido o revocado: `404 PREV-001` |

Reglas:

- El `slug` es opcional; si no se envía se genera desde el título y se deduplica.
- En `/api/v1/admin/articles/**`, un `EDITOR` solo puede listar y consultar sus propios
  artículos y editar los que sigan en borrador (incluida la portada, las revisiones y la
  restauración). Cualquier intento sobre un artículo ajeno o sobre uno en revisión,
  publicado o archivado responde `403 AUTH-003`; publicar, despublicar, archivar, programar,
  eliminar y generar difusión social también responden `403`. El `ADMIN` no tiene esas
  restricciones.
- **Flujo editorial**: `POST .../submit-review` solo se permite desde `DRAFT` (autor o
  administrador), exige contenido y portada listos (`400 ART-005` si faltan) y pasa el
  artículo a `IN_REVIEW`; desde otro estado responde `409 ART-006`. Un `EDITOR` con un
  artículo en `IN_REVIEW` queda en solo lectura (`403 AUTH-003` al intentar editarlo).
- `POST .../return-to-draft` es solo para `ADMIN` y solo desde `IN_REVIEW`; limpia
  `scheduledAt`. `publish`, `unpublish` y `archive` también limpian la programación. El
  administrador puede publicar directamente desde `DRAFT` o `IN_REVIEW`.
- **Programación**: `POST .../schedule` exige `ADMIN`, un artículo en `DRAFT` o `IN_REVIEW`
  (`409 ART-006` si no), contenido y portada listos (`400 ART-005`) y una fecha futura
  (`400 ART-007`); pasa el artículo a `IN_REVIEW` y fija `submittedAt` si faltaba.
  `DELETE .../schedule` cancela la programación y deja el artículo en `IN_REVIEW`
  (`409 ART-006` si no había `scheduledAt`). `ScheduledPublishingService.publishDue()` se
  ejecuta periódicamente (`PUBLISHING_CHECK_INTERVAL`, activable con `PUBLISHING_ENABLED`),
  publica los artículos vencidos fijando `publishedAt = scheduledAt`, limpia `scheduledAt` y
  registra `article.publish_scheduled` con el actor «Sistema».
- **Previsualización**: el token aleatorio de 32 bytes solo se guarda como hash SHA-256 en
  `articles.preview_token_hash` (único) junto a `preview_created_at`; se crea o regenera con
  `POST .../preview-link` y se revoca con `DELETE .../preview-link` (`404 PREV-001` si no
  había enlace). `AdminArticleDetail.previewActive` indica si hay enlace activo. La URL es
  `{SITE_BASE_URL}/previsualizacion/{token}`; `GET /api/v1/preview/{token}` devuelve
  `ArticleDetail` sin importar el estado con `Cache-Control: no-store` y
  `X-Robots-Tag: noindex, nofollow`. La página web `/previsualizacion/:token` muestra un
  aviso y `meta robots` `noindex,follow`.
- **Auditoría**: se registran en `audit_log` las acciones de artículos (`create`, `update`,
  `delete`, `submit_review`, `return_to_draft`, `publish`, `publish_scheduled`, `unpublish`,
  `archive`, `schedule`, `cancel_schedule`, `preview_link.create`, `preview_link.revoke`,
  `cover.upload`, `cover.update`, `cover.delete`, `revision.restore`), usuarios (`user.update`,
  `user.password.reset`, `user.two-factor.reset`, `user.delete`), invitaciones
  (`invitation.create`, `invitation.revoke`, `invitation.accept`) y 2FA (`two-factor.enable`,
  `two-factor.disable`, `two-factor.recovery_codes`), con el nombre del actor como
  instantánea. Las tareas automáticas usan el actor «Sistema». `GET /api/v1/admin/audit`
  (solo `ADMIN`) devuelve el registro paginado, los más recientes primero.
- **Resumen editorial**: `GET /api/v1/admin/dashboard` devuelve contadores y hasta 5
  artículos por lista (ordenados por `updatedAt` descendente): `drafts` (`DRAFT`),
  `inReview` (`IN_REVIEW` sin `scheduledAt`), `scheduled` (`IN_REVIEW` con `scheduledAt`,
  por fecha ascendente), `missingCover` (no archivados sin portada), `missingAlt` (no
  archivados con portada y `altText` vacío o solo espacios) y `upcomingReleases` (próximos
  lanzamientos no ocultos desde hoy en Europe/Madrid). Un `EDITOR` solo ve sus propios
  artículos en contadores y listas; los lanzamientos próximos son globales.
- Publicar exige título, entradilla, cuerpo, categoría, slug único y portada (`ART-005`).
- Archivar un artículo hace que su URL pública responda `410`.
- Cada `PUT` guarda la versión anterior en `article_revisions` con editor y fecha.
- Las categorías con artículos no se pueden borrar (`CATEGORY_IN_USE`).
- La categoría sigue siendo un desplegable con las cuatro categorías base, pero actúa solo
  como etiqueta interna y visual: no genera secciones públicas ni enlaces
  `/categorias/:slug`. Bandas y etiquetas se escriben a mano en dos campos de chips, sin
  catálogo que consultar.
- Las cuatro categorías base (Noticias, Conciertos, Lanzamientos y Entrevistas) se siembran
  con `V4__base_categories.sql`; producción no depende del seed de desarrollo.
- El radar editorial (`/admin/radar`) usa un desplegable de género con «Sin género» y los 16
  géneros del catálogo (`ReleaseGenre`); la API rechaza con `400 GEN-001` cualquier otro valor
  y guarda la etiqueta y el slug canónicos.
- Al guardar, cada nombre se resuelve contra la ficha existente (sin distinguir
  mayúsculas) o se crea una nueva con su slug. La banda escrita en el editor queda
  enlazada a `/bandas/{slug}`, que lista sus noticias publicadas.
- `/articulos` (Noticias) reúne todos los artículos publicados sin filtrar por categoría; la
  categoría solo se muestra como etiqueta en tarjetas y detalle. Las antiguas
  `/categorias/lanzamientos` redirigen a `/lanzamientos` y el resto de `/categorias/:slug`
  a `/articulos`; `/radar` redirige a `/lanzamientos`.

## Markdown y saneado

`MarkdownService` usa commonmark con tablas GFM y autolinks. El HTML resultante pasa por
la lista blanca de OWASP (`HtmlPolicyBuilder`):

- Etiquetas: párrafos, encabezados, listas, citas, código, enlaces, imágenes, tablas y
  `figure`/`figcaption`.
- Enlaces con `rel="nofollow"` y solo `http`, `https` y `mailto`.
- Se eliminan `script`, `style`, manejadores `on*` y cualquier atributo fuera de la lista.

El HTML crudo se permite para que la redacción pueda maquetar con `<figure>`/`<img>`, pero
siempre se sanea antes de guardarlo o servirlo. El mismo servicio calcula los minutos de
lectura.

## Portada del artículo

No existe biblioteca de medios: cada artículo tiene su propia portada, creada desde su
editor y eliminada con él.

- `StorageService` abstrae el almacenamiento. La implementación actual es
  `LocalStorageService` (disco); en M5 se añadirá R2/S3 sin tocar los servicios.
- Al subir se guarda el original y se generan dos variantes WebP:
  - `thumb` (480 px de ancho) para tarjetas y listados.
  - `hero` (1600 px de ancho) para el detalle.
- Si la JVM no puede escribir WebP, las variantes caen a PNG en lugar de fallar.
- Formatos admitidos: JPEG, PNG, WebP y GIF; máximo 10 MB.
- El texto alternativo vacío cae al titular del artículo. El crédito es opcional.
- La API pública expone `cover` con sus `variants`, y el frontend elige `thumb` o `hero`
  según el contexto; nunca descarga el original en el portal.
- Reemplazar una portada borra la anterior y sus variantes. Quitarla o eliminar el
  artículo hace lo mismo con sus archivos; no quedan huérfanos.
- Las imágenes se sirven en `/media/**` con caché pública de 30 días (`immutable`).
- El panel sube la portada al seleccionar el archivo si el artículo ya existe y, en
  artículos nuevos, al guardar el borrador. Si la subida falla, el artículo se guarda y el
  editor permite reintentarla.

## Panel de redacción (Angular)

Rutas bajo `/admin`, renderizadas en cliente (`RenderMode.Client`), y dos rutas públicas
nuevas para aceptar invitaciones y ver previsualizaciones:

| Ruta | Contenido |
|---|---|
| `/admin/login` | Acceso en dos pasos: email y contraseña y, si la cuenta tiene 2FA, código TOTP o de recuperación; tras entrar redirige a `/admin` (o al `returnUrl` indicado) |
| `/admin` | Resumen editorial: contadores de borradores, en revisión, programados, sin portada y sin texto alternativo, listas de hasta 5 artículos por sección y lanzamientos próximos; el redactor ve solo sus artículos. Es la página de inicio tras el login |
| `/admin/articulos` | Listado con filtros por estado (incluido «En revisión») y texto; el administrador ve todos y tiene acciones de estado y borrado; el redactor ve «Mis artículos» sin acciones editoriales («Editar» en borradores y «Ver» en el resto) |
| `/admin/articulos/nuevo` | Editor de artículo nuevo (el redactor crea borradores y puede guardarlos y enviarlos a revisión) |
| `/admin/articulos/:id` | Editor con vista previa, autoguardado, clasificación, historial, flujo editorial, programación, enlace de previsualización y difusión social; el redactor solo edita sus borradores y el resto lo ve en solo lectura |
| `/admin/radar` | CRUD editorial del radar de lanzamientos (se publica en `/lanzamientos`); solo `ADMIN` |
| `/admin/agenda` | Sincronización con Ticketmaster, historial y curación de conciertos; solo `ADMIN` |
| `/admin/contactos` | Contactos de prensa con búsqueda, filtro por categoría y descarga CSV/Excel; solo `ADMIN` |
| `/admin/redactores` | Gestión de perfiles de redactor (búsqueda, filtros de rol —por defecto `EDITOR`— y estado, edición, restablecimiento de contraseña, badge `2FA activo`/`Sin 2FA`, restablecimiento de 2FA de terceros, activar/desactivar y borrado) e invitaciones: alta mediante invitación sin contraseña, enlace manual copiable si no hay SMTP y listado de invitaciones pendientes con revocación; solo `ADMIN` |
| `/admin/auditoria` | Registro de auditoría con etiquetas legibles (incluidas las acciones de 2FA), código de acción y paginación de 20; solo `ADMIN` |
| `/admin/cuenta` | Cambio de contraseña y gestión de la verificación en dos pasos del usuario autenticado: alta con QR y clave manual, activación con código, panel de códigos de recuperación, regeneración y desactivación |
| `/admin/invitar/:token` | Página pública de aceptación de invitación (contraseña y confirmación); al aceptar inicia sesión y redirige a `/admin` |
| `/previsualizacion/:token` | Previsualización pública del artículo en cualquier estado, con aviso y `meta robots` `noindex,follow`; enlace no válido muestra un estado vacío sin filtrar datos |

Detalles:

- `AuthService` mantiene el access token en memoria y restaura la sesión con la cookie al
  cargar. `authInterceptor` reintenta una vez tras refrescar y redirige al login si falla.
  `login` devuelve un `LoginOutcome` (sesión o reto 2FA); `loginTwoFactor` canjea el reto y
  emite la sesión. Expone además `getTwoFactorStatus`, `setupTwoFactor`, `enableTwoFactor`,
  `disableTwoFactor` y `regenerateTwoFactorRecoveryCodes`. Los endpoints `/api/v1/auth/login`
  y `/api/v1/auth/login/2fa` son públicos para el interceptor.
- `/admin/login` alterna entre el paso de credenciales y el de código (`step` `'credentials'`
  o `'twoFactor'`, formulario `codeForm` con control `#code`). Si llega `AUTH-010` (reto
  caducado) vuelve al paso 1 con el aviso «La verificación en dos pasos ha caducado. Introduce
  de nuevo tus credenciales.». «← Usar otra cuenta» vuelve al paso 1; un código incorrecto
  (`AUTH-011`) mantiene el paso 2 para reintentar.
- `/admin/cuenta` muestra el estado (`Activada`, `Configuración pendiente` o `Desactivada`) y
  trabaja con los modos `idle`, `setupPassword`, `setupVerify`, `regenerate` y `disable`. El
  alta pide la contraseña actual, muestra el QR (`qrDataUrl`) y la clave manual en Base32, y
  exige un código antes de activar. Tras activar o regenerar se muestra el panel de códigos
  de recuperación (`XXXXX-XXXXX`) con «Copiar códigos» y «He guardado los códigos»; los
  códigos solo se muestran una vez. Desactivar y regenerar piden contraseña y un código TOTP
  o de recuperación.
- `/admin/redactores` muestra `2FA activo` o `Sin 2FA` en cada perfil y ofrece
  `Restablecer 2FA` solo si `twoFactorEnabled && !isSelf`; pide confirmación, llama a
  `resetUserTwoFactor(id)` y avisa con «Verificación en dos pasos restablecida para
  {displayName}».
- `adminGuard` protege el layout; las rutas públicas siguen siendo SSR. `adminOnlyGuard`
  protege `radar`, `agenda`, `contactos`, `redactores` y `auditoria` y redirige a
  `/admin/articulos` si el usuario no es `ADMIN`. La navegación del administrador tiene 8
  enlaces (Inicio, Artículos, Radar, Agenda, Contactos, Redactores, Auditoría y Cuenta); la
  del redactor, 3 (Inicio, Mis artículos y Cuenta); «Ver el portal ↗» queda fuera de la
  lista. La etiqueta del rol se muestra en español («Administrador» / «Redactor»).
- En el editor, un redactor ve el formulario en solo lectura cuando el artículo ya no es un
  borrador (`isReadOnly`): en revisión avisa de que un administrador debe devolverlo a
  borrador para poder editarlo y en publicados/archivados de que un administrador debe
  reabrirlo. Se deshabilita el formulario, se ocultan Publicar, Archivar, Despublicar, el
  panel de difusión en redes, «Zona peligrosa», el botón «Redes» y «Restaurar», y las
  acciones de portada quedan deshabilitadas u ocultas. Sus borradores nuevos o existentes
  muestran un aviso de que los cambios se guardan como borrador.
- Flujo editorial en el editor: «Enviar a revisión» solo se muestra al redactor en
  borradores (incluido el nuevo); guarda cambios y portada y después llama a
  `submitReview`; si el envío falla tras guardar, el artículo sigue en borrador y se
  muestra el error. «Programar» es solo para el administrador en artículos existentes en
  `DRAFT` o `IN_REVIEW` y llama directamente a `scheduleArticle`; «Cancelar programación»
  aparece si hay `scheduledAt`. Las acciones de administración dependen del estado
  («Devolver a borrador» en `IN_REVIEW`, «Publicar» en `DRAFT`/`IN_REVIEW`, «Despublicar» en
  `PUBLISHED`, «Archivar» si no está archivado). El bloque de previsualización está
  disponible para administrador y autor en artículos existentes (también en solo lectura);
  tras recargar solo se muestra el estado activo y hay que regenerar el enlace para copiar
  la URL. Botones y autoguardado quedan bloqueados mientras hay una operación en curso.
- El editor previsualiza Markdown con debounce de 500 ms y autoguarda a los 2,5 s de
  inactividad si el formulario es válido (nunca en solo lectura).
- `/admin/redactores` crea la invitación sin pedir contraseña, muestra el enlace manual con
  botón de copiar cuando la entrega es manual y lista las invitaciones pendientes con
  acción de revocar. Las fechas del panel se formatean con `formatDateTime` en
  `Europe/Madrid`.
- La tarjeta «Portada» permite seleccionar imagen, alt y crédito, guardar metadatos y
  quitarla. Muestra la previsualización local antes de subir y la variante `thumb` después.
- La tarjeta «Clasificación» usa `NameListInput`: los nombres se añaden con Enter, coma
  o al salir del campo, se pegan varios separados por comas y se quitan con su botón o
  Backspace. Admite hasta 20 bandas y 20 etiquetas; las fichas se crean al guardar la
  noticia, sin una sección de taxonomía aparte.
- `/admin/radar` permite el CRUD completo de lanzamientos con un desplegable de género («Sin
  género» o uno de los 16 géneros del catálogo); al editar se normaliza a la etiqueta canónica.
  Los cambios se reflejan en la tabla pública `/lanzamientos`, que tiene su propio desplegable
  de género («Todos» + 16 géneros) y muestra el formato en la columna «Tipo».
- El historial permite restaurar cualquier versión anterior.

## Contactos de prensa e imagen

- La fuente única sigue siendo `docs/contactos-prensa-e-imagenes.csv` (coma) y
  `docs/contactos-prensa-e-imagenes-excel.csv` (punto y coma) en el repo raíz.
- `PressContactService` lee el CSV desde `blastbeast.press-contacts.csv-path` (por defecto
  `../docs/contactos-prensa-e-imagenes.csv`). En Docker, el compose monta `./docs` en
  `/app/docs` en solo lectura.
- `GET /api/v1/admin/press-contacts` exige rol `ADMIN` y devuelve las filas como JSON. No
  hay ruta pública ni copia estática en la web.
- `/admin/contactos` permite buscar, filtrar por categoría y descargar la selección en CSV
  o Excel. La descarga se genera en el navegador con los datos ya autenticados.
- Si el CSV no existe o le faltan columnas, la API responde `503 PRESS-001` y la página
  muestra un aviso; no se inventan contactos ni se degrada a una lista vacía.

## Seed de desarrollo

`src/main/resources/db/dev/R__seed.sql` crea/actualiza el usuario de redacción (rol
`ADMIN`) y mantiene el contenido de ejemplo de M1. Es repetible y no se carga en producción.
El admin del seed arranca sin 2FA (las columnas de `V7` tienen valores por defecto
compatibles); se activa manualmente desde `/admin/cuenta` y se puede restablecer con
`POST /api/v1/admin/users/{id}/two-factor/reset`.

## Pruebas

- Backend: 140 tests unitarios (26 suites) y 103 de integración con Testcontainers (18
  suites), con JaCoCo en 94,5 % de líneas (2352/2488) y 75,3 % de ramas (621/825) del
  paquete de servicios. El correo añade `InvitationMailerTest` (7 casos: sin SMTP, sin
  `JavaMailSender`, HTML + texto con escape, horario de invierno y verano, remitente
  personalizado y por defecto, saludo genérico sin caducidad y fallo SMTP) e
  `InvitationEmailIT` (2 casos con `JavaMailSender` simulado: entrega `email` con enlace
  válido para la invitación y fallback `manual` si el SMTP falla). La 2FA añade
  `TotpGeneratorTest` (vectores RFC 6238, Base32, ventana de tolerancia y formato),
  `TwoFactorCryptoTest` (AES-256-GCM y HMAC-SHA256), `TwoFactorServiceTest`,
  `QrCodeGeneratorTest` y amplía `JwtServiceTest`, `LoginRateLimiterTest`,
  `AuthenticationServiceTest` y `PasswordResetServiceTest`; `TwoFactorIT` (10 casos) cubre
  alta con QR y clave manual, validaciones, login en dos pasos con TOTP, código de
  recuperación de un solo uso, rate limit separado, validaciones del login 2FA,
  desactivación, regeneración y desactivación con recuperación, reset por administrador y
  limpieza de 2FA con el reset de emergencia de contraseña. La sección 6 añade
  `EditorialWorkflowIT` (2 casos: borrador → revisión → publicado, devolución a borrador,
  programación, cancelación y publicación automática de vencidos), `PreviewAndAuditIT` (2
  casos: creación/revocación/regeneración del enlace de previsualización, acceso público
  con `no-store` y `noindex`, y registro de auditoría solo para `ADMIN`) y `DashboardIT` (2
  casos: contadores y listas del resumen editorial y alcance limitado del redactor).
  `AdminUserIT` (6 casos) cubre ahora invitaciones: alta y listado de pendientes, entrega
  manual sin SMTP, revocación, aceptación con creación de perfil y sesión, validaciones y
  errores (`INV-*`), y `403` de un redactor. Se mantienen `EditorRoleIT` (4 casos),
  `AdminArticleCoverIT` (8 casos) y `AdminArticleIT` (12 casos).
- Frontend: 34 ficheros y 200 tests unitarios en verde (páginas públicas, Lanzamientos,
  redacción, flujo editorial del editor, dashboard, auditoría con etiquetas 2FA,
  invitaciones, login en dos pasos con `login-page.spec.ts`, gestión 2FA completa en
  `/admin/cuenta`, restablecimiento de 2FA en redactores, contactos de prensa, agenda
  editorial, campo de chips `NameListInput`, `adminOnlyGuard`, página de redactores y
  listado de artículos por rol).
- E2E (Playwright): 46 tests (42 de escritorio + 4 móviles): 15 de accesibilidad (14
  páginas públicas nuevas incluidas invitación y previsualización no válidas + login y
  panel con las 7 páginas de administración nuevas), 8 de administración (dashboard,
  invitaciones y auditoría; flujo completo de redactor invitado con previsualización,
  revisión, programación/cancelación, devolución, publicación y solo lectura; CRUD de
  artículos y lanzamientos; filtros; contactos; agenda), 19 públicos y 4 móviles. Cero
  violaciones axe WCAG 2.1 AA y sin scroll horizontal a 390/412 px en las páginas nuevas.
  Los 46 e2e existentes no añaden flujos 2FA: `adminAuthHeaders` espera `accessToken` en la
  respuesta del login y funcionan con el admin del seed sin 2FA.
- Lighthouse (móvil, 5 pasadas, mediana del 2026-12-23, tras desactivar el CSS crítico
  inline que provocaba CLS en el detalle): rendimiento 0,95 en portada, 0,98 en Noticias,
  0,93 en detalle y 1,00 en Sobre; accesibilidad, buenas prácticas y SEO 1,00 en las cuatro
  URLs y CLS 0,0000 en las 20 pasadas.
- Verificación manual en navegador: login, restauración de sesión, guard, CRUD de
  artículos y clasificación manual, subida y reemplazo de portada con variantes, borrado
  conjunto, revisiones, 404/410 públicos, logout, flujo de roles con invitación y
  aceptación, resumen editorial, auditoría y revisión visual móvil/escritorio de las
  páginas nuevas.

Cubierto en M4: Testcontainers, e2e Playwright y auditoría a11y. Ver
[`05-calidad.md`](./05-calidad.md).

## Docker

- La imagen de la API usa `eclipse-temurin:21-jre-jammy` (glibc) porque `webp-imageio`
  necesita libc nativa. Con Alpine las variantes caerían a PNG.
- El volumen `media` persiste `/app/data/media`.
- Caddy enruta `/media/*` a la API además de `/api/*` y `/actuator/*`.
- Variables nuevas en Compose: `JWT_SECRET`, `AUTH_COOKIE_SECURE`, `AUTH_COOKIE_DOMAIN`,
  `STORAGE_PUBLIC_BASE_URL`, `ADMIN_EMAIL`, `ADMIN_PASSWORD`, `ADMIN_DISPLAY_NAME`,
  `INVITATION_TTL`, `PUBLISHING_ENABLED`, `PUBLISHING_CHECK_INTERVAL`, `MAIL_FROM`,
  `MAIL_FROM_NAME`, las opcionales de SMTP (`SPRING_MAIL_HOST`, `SPRING_MAIL_PORT`,
  `SPRING_MAIL_USERNAME`, `SPRING_MAIL_PASSWORD`, `SPRING_MAIL_SMTP_AUTH`,
  `SPRING_MAIL_SMTP_STARTTLS_ENABLE`), los timeouts (`MAIL_SMTP_CONNECTION_TIMEOUT`,
  `MAIL_SMTP_TIMEOUT`, `MAIL_SMTP_WRITE_TIMEOUT`) y las de 2FA (`TOTP_ENCRYPTION_KEY`,
  `TWO_FACTOR_CHALLENGE_TTL`, `TWO_FACTOR_RECOVERY_CODE_COUNT`). Sin `SPRING_MAIL_HOST` el
  envío de invitaciones es manual; `PUBLISHING_ENABLED=false` desactiva la publicación
  automática programada.
- El compose de desarrollo incluye **Mailpit** (`axllent/mailpit:v1.35.1`; SMTP en
  `mailpit:1025` y `localhost:1025`, UI en `http://localhost:8025`) para capturar los
  correos sin salir a Internet. `.env.example` apunta la API a `mailpit:1025` sin auth ni
  STARTTLS; sin `.env` o con `SPRING_MAIL_HOST=` vacío la entrega sigue siendo manual.
  Mailpit no está en `docker-compose.prod.yml`.
- `JWT_SECRET` y `TOTP_ENCRYPTION_KEY` son obligatorios en producción (mínimo 32
  caracteres/bytes); `ops/generate-env.sh` genera ambos con `openssl rand -base64 48`. Los
  perfiles `dev`/`local` y el Compose de desarrollo usan claves de desarrollo para los dos
  (`application-dev.yml`, `application-local.yml` y `docker-compose.yml`); nunca reutilices
  esas claves fuera de tu máquina. `docker-compose.prod.yml` exige `TOTP_ENCRYPTION_KEY` y
  no arranca sin ella.
