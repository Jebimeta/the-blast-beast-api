# Arquitectura — Portal de noticias de heavy metal

> Documento vivo. Versión 0.8 (M0–M5 implementados; M5 pendiente solo del despliegue real).

## 1. Objetivo y alcance

Portal de noticias de heavy metal con publicación real y valor de portfolio. Dos usos:

1. **Público**: leer Noticias y Lanzamientos, consultar la Agenda de conciertos, buscar,
   seguir bandas y suscribirse al RSS global.
2. **Redacción**: un administrador publica y gestiona todo el panel (incluidos los perfiles
   de redactor); los redactores que crea solo escriben y editan sus propios borradores.

**Fuera del MVP** (diseñado, no construido): comentarios, newsletter con doble opt-in, multipublicación en redes.

**Criterio de éxito del MVP**: publicar 20 noticias reales, cargar en < 2,5 s en 4G, Lighthouse ≥ 95 en SEO y ≥ 90 en rendimiento, y estar indexado correctamente.

---

## 2. Stack

| Capa | Elección | Motivo |
|---|---|---|
| Lenguaje back | **Java 21.0.13 LTS** (Temurin) | LTS, records, pattern matching, virtual threads disponibles. |
| Framework back | **Spring Boot 3.5.16** | Última 3.x estable (la 4.x sigue en RC). Se sube a 4.x cuando MapStruct/springdoc estén alineados. |
| Persistencia | **PostgreSQL 17** | Búsqueda full-text nativa (`tsvector` + GIN), mejor free tier (Neon/Supabase) y estándar en ofertas Java. |
| Migraciones | **Flyway** | Sustituye `ddl-auto: update`. |
| Contrato | **OpenAPI 3.0 + openapi-generator (delegate)** | Se conserva tu patrón API-first. La 3.1 aún no está soportada por el generador elegido. |
| Mapeo | **MapStruct** | Se conserva. |
| Frontend | **Angular 22.2.6 + SSR** (Node 24 LTS) | Se conserva tu stack; SSR es obligatorio para SEO. |
| Estilos | **Tailwind 4** (PrimeNG se valorará para el admin de M2) | El sitio público no necesita una librería de componentes. |
| Tests back | JUnit 5, AssertJ, Mockito (Testcontainers en M4) | Unitarios rápidos ahora; integración real más adelante. |
| Tests front | Vitest/Jasmine + Playwright (e2e) | Unitarios + flujo crítico. |
| Infra | Docker multi-stage, Compose, GitHub Actions | Demostrable en el portfolio. |

---

## 3. Repositorios

**Dos repositorios independientes**, cada uno con su CI, su Dockerfile y su historial:

```
the-blast-beast-api/          # Spring Boot
├── src/main/java/com/theblastbeast/
├── src/main/resources/openapi/openapi.yaml
├── src/main/resources/db/migration/
├── Dockerfile
└── .github/workflows/api.yml

the-blast-beast-web/          # Angular + SSR
├── src/app/
├── Dockerfile
└── .github/workflows/web.yml
```

El `docker-compose.yml` de la raíz del workspace orquesta los dos para desarrollo local;
no se publica en ninguno de los dos repos.

Motivo: separación de responsabilidades y ciclos de despliegue, que es lo que encontrará
cualquier equipo real. Cada repo se puede clonar, construir y desplegar por separado.

---

## 4. Backend

### 4.1 Paquetes

```
com.theblastbeast
├── BlastBeastApplication.java
├── config/                 # Security, Web (converters), OpenAPI, CORS
├── properties/             # @ConfigurationProperties tipadas
├── controller/             # implementa *ApiDelegate (generado)
├── mapper/                 # MapStruct: entidad -> VO
├── service/                # ArticleService, ReleaseService, ConcertService, FeedService, SitemapService…
├── repository/             # Spring Data + búsqueda full-text nativa
├── domain/
│   ├── entity/             # entidades JPA
│   └── vo/                 # generado por OpenAPI
└── exception/              # BusinessException, ErrorCode, GlobalExceptionHandler
```

**Cambio deliberado respecto al repo antiguo:** un servicio por agregado con métodos por caso de uso (`ArticleCommandService.publish`, `ArticleQueryService.findBySlug`) en lugar de interfaz+impl por operación. Con 40 clases para un CRUD el coste de navegación supera el beneficio. Se mantiene el patrón por operación cuando la operación es realmente compleja (p. ej. `PublishArticleService` con validaciones y eventos).

### 4.2 Convenciones

- Logging `INIT - Clase -> metodo()` / `END - Clase -> metodo()` (tu formato).
- Errores con `AppErrorCode` y `ProblemDetail` (RFC 9457) como cuerpo.
- `@ConfigurationProperties` + `@Validated` para toda configuración.
- `ddl-auto: validate`; esquema solo por Flyway.
- Entidades nunca en la capa web.
- Auditoría JPA (`@CreatedDate`, `@LastModifiedBy`).
- Transacciones en la capa de servicio, nunca en el controlador.

### 4.3 Modelo de datos

```mermaid
erDiagram
    USERS ||--o{ ARTICLES : escribe
    USERS ||--o{ ARTICLE_REVISIONS : edita
    USERS ||--o{ REFRESH_TOKENS : posee
    USERS ||--o{ USER_INVITATIONS : invita
    USERS ||--o{ USER_RECOVERY_CODES : recupera
    USERS ||--o{ AUDIT_LOG : actor
    CATEGORIES ||--o{ ARTICLES : clasifica
    ARTICLES }o--|| MEDIA_ASSETS : portada
    ARTICLES ||--o{ ARTICLE_REVISIONS : historial
    ARTICLES }o--o{ BANDS : menciona
    ARTICLES }o--o{ TAGS : etiqueta
    USERS ||--o{ NEWSLETTER_SUBSCRIBERS : gestiona

    USERS {
        bigint id PK
        varchar email UK
        varchar password_hash
        varchar display_name
        varchar role "ADMIN | EDITOR"
        varchar status "ACTIVE | DISABLED"
        varchar totp_secret "cifrado AES-256-GCM"
        boolean totp_enabled
        bigint totp_last_used_step
        timestamptz created_at
    }
    ARTICLES {
        bigint id PK
        varchar slug UK
        varchar title
        varchar excerpt
        text body_md
        text body_html
        bigint category_id FK
        bigint author_id FK
        bigint cover_media_id FK
        varchar status "DRAFT | IN_REVIEW | PUBLISHED | ARCHIVED"
        timestamptz published_at
        timestamptz submitted_at
        timestamptz scheduled_at
        varchar preview_token_hash UK
        timestamptz preview_created_at
        int reading_minutes
        varchar seo_title
        varchar seo_description
        tsvector search_vector
        timestamptz created_at
        timestamptz updated_at
    }
    USER_INVITATIONS {
        bigint id PK
        varchar email
        varchar display_name
        varchar token_hash UK
        timestamptz expires_at
        timestamptz accepted_at
        timestamptz revoked_at
        bigint created_by FK
        timestamptz created_at
    }
    USER_RECOVERY_CODES {
        bigint id PK
        bigint user_id FK
        varchar code_hash "HMAC-SHA256"
        timestamptz used_at
        timestamptz created_at
    }
    AUDIT_LOG {
        bigint id PK
        bigint actor_id FK "nullable, on delete set null"
        varchar actor_name
        varchar action
        varchar entity_type
        bigint entity_id
        text summary
        timestamptz created_at
    }
    CATEGORIES {
        bigint id PK
        varchar slug UK
        varchar name
        varchar description
        int sort_order
    }
    BANDS {
        bigint id PK
        varchar slug UK
        varchar name
        varchar country
        int formed_year
        varchar genre
        varchar website
        varchar bandcamp_url
        varchar spotify_url
    }
    TAGS {
        bigint id PK
        varchar slug UK
        varchar name
    }
    MEDIA_ASSETS {
        bigint id PK
        varchar storage_key UK
        varchar mime_type
        int width
        int height
        bigint bytes
        varchar alt_text
        varchar credit
        timestamptz created_at
    }
    ARTICLE_REVISIONS {
        bigint id PK
        bigint article_id FK
        bigint editor_id FK
        text body_md
        timestamptz created_at
    }
    NEWSLETTER_SUBSCRIBERS {
        bigint id PK
        varchar email UK
        varchar status
        varchar confirm_token
        timestamptz confirmed_at
    }
    REFRESH_TOKENS {
        bigint id PK
        bigint user_id FK
        varchar token_hash UK
        timestamptz expires_at
        boolean revoked
    }
```

Notas:

- `search_vector` es columna generada (`to_tsvector('spanish', title || ' ' || excerpt || ' ' || body_html)`) con índice GIN. Búsqueda sin Elasticsearch.
- `article_revisions` da historial y deshacer: barato de implementar, muy visible en una demo.
- `article_bands` y `article_tags` son tablas puente M:N.
- No hay biblioteca de medios: las portadas y sus variantes viven en `media_assets` y los
  archivos en almacenamiento local (`StorageService`, con R2/S3 previsto para M5).
- `articles.status` incluye `IN_REVIEW` (flujo borrador → revisión → publicado);
  `scheduled_at` guarda la publicación programada, `submitted_at` el último envío a revisión y
  `preview_token_hash` (único, SHA-256) + `preview_created_at` el enlace de previsualización.
- `user_invitations` guarda solo el hash SHA-256 del token de invitación, con caducidad (72 h
  por defecto), un solo uso (`accepted_at`) y revocación (`revoked_at`).
- `audit_log` conserva la instantánea `actor_name` aunque se borre el usuario
  (`actor_id` nullable, `on delete set null`).
- 2FA (`V7__two_factor_auth.sql`): `users.totp_secret` (cifrado AES-256-GCM), `totp_enabled`
  (`false` por defecto), `totp_last_used_step` (anti-replay) y la restricción
  `chk_users_totp_consistency`; `user_recovery_codes` guarda solo el hash HMAC-SHA256 de los
  códigos de recuperación con `used_at` para el un solo uso.
- El esquema completo son 19 tablas de dominio con migraciones Flyway `V1`–`V7`
  (`V6__editorial_workflow.sql` añade el flujo editorial, invitaciones y auditoría y
  `V7__two_factor_auth.sql` la autenticación en dos pasos).
- Imágenes en object storage (Cloudflare R2); la BD solo guarda metadatos.

### 4.4 API (`/api/v1`)

**Público — implementado (M1 y ampliaciones posteriores):**

| Método | Ruta | Descripción |
|---|---|---|
| GET | `/articles` | Listado paginado; filtros `category`, `tag`, `band`, `q`, `sort`, `page`, `size` |
| GET | `/articles/featured` | Cinco noticias destacadas |
| GET | `/articles/random` | Un artículo publicado aleatorio (para el 404) |
| GET | `/articles/{slug}` | Detalle; 404 si no existe o es borrador, 410 si archivado |
| GET | `/categories` | Categorías con conteo de publicados (etiquetas internas/visuales) |
| GET | `/releases` | Lanzamientos visibles con fecha de hoy o posterior (`Europe/Madrid`), ordenados por fecha; filtros `genre` (slug o etiqueta del catálogo de 16 géneros), `type`, `page`, `size` (máx. 100); facetas, totales y paginación solo sobre los vigentes |
| GET | `/releases/calendar.ics` | Calendario iCalendar de los lanzamientos visibles desde hoy (`months`) |
| GET | `/concerts` | Agenda pública; filtros de género, ciudad, banda y fecha, con paginación |
| GET | `/concerts/facets` | Facetas globales para los filtros de la agenda |
| GET | `/concerts/{slug}` | Detalle de concierto en la API (la web solo publica el listado `/agenda`) |
| GET | `/bands/{slug}` | Banda + noticias relacionadas |
| GET | `/search?q=` | Búsqueda full-text (mínimo 2 caracteres) |
| GET | `/ping` | Estado del servicio |

`sort` acepta `latest`, `oldest` y `relevance`. Los filtros se combinan entre sí. El listado
devuelve `content`, `page`, `size`, `totalElements`, `totalPages`, `first` y `last`.
`category` sigue disponible en la API, pero la web ya no lo usa para separar secciones:
`/articulos` (Noticias) reúne todos los artículos publicados y la categoría se muestra solo
como etiqueta. Los lanzamientos ocultos no aparecen en `/releases` ni en el `.ics`; además,
el listado público, sus facetas, totales y paginación solo incluyen fechas de hoy en
adelante (`Europe/Madrid`), así que un lanzamiento desaparece de la tabla al pasar su día y
el histórico queda disponible en `/api/v1/admin/releases`. La agenda excluye ocultos,
cancelados y archivados. El género de los lanzamientos se valida contra un catálogo cerrado
de 16 géneros (`ReleaseGenre`), tanto al filtrar como al crear o editar desde el panel.

**Redacción — implementado (M2, perfiles con rol y sección 6):**

| Método | Ruta | Auth | Descripción |
|---|---|---|---|
| POST | `/auth/login` | — | Access (JSON) + refresh (cookie HttpOnly), o reto 2FA (`LoginResponse`) si la cuenta tiene 2FA |
| POST | `/auth/login/2fa` | — | Completa el login con `{challengeToken, code}` TOTP o de recuperación y emite la sesión |
| POST | `/auth/refresh` | cookie | Rota el refresh token |
| POST | `/auth/logout` | cookie | Revoca |
| GET | `/auth/me` | autenticado | Perfil actual |
| POST | `/auth/password` | autenticado | Cambio de contraseña y revocación de sesiones |
| GET | `/auth/2fa` | autenticado | Estado 2FA (`enabled`, `pendingSetup`, `recoveryCodesRemaining`) |
| POST | `/auth/2fa/setup`, `/enable`, `/disable`, `/recovery-codes` | autenticado | Alta con QR y clave manual, activación, desactivación y regeneración de códigos de recuperación |
| GET | `/auth/invitations/{token}` | — | Consulta pública de una invitación vigente |
| POST | `/auth/invitations/accept` | — | Acepta la invitación, crea el `EDITOR` y devuelve sesión |
| GET/POST | `/admin/articles…` | ADMIN / EDITOR | Listado y alta; el `EDITOR` solo lista sus propios artículos |
| POST | `/admin/articles/preview` | ADMIN / EDITOR | Vista previa Markdown saneada |
| GET/PUT | `/admin/articles/{id}` | ADMIN / EDITOR | Detalle y edición; el `EDITOR` solo edita sus propios borradores |
| POST | `/admin/articles/{id}/submit-review`, `return-to-draft` | ADMIN / EDITOR (`return-to-draft` solo ADMIN) | Enviar a revisión y devolver a borrador (limpia programación) |
| POST/DELETE | `/admin/articles/{id}/schedule` | ADMIN | Programar publicación futura o cancelar la programación |
| POST/DELETE | `/admin/articles/{id}/preview-link` | ADMIN / EDITOR | Crear/regenerar o revocar el enlace de previsualización (administrador o autor) |
| POST | `/admin/articles/{id}/publish`, `unpublish`, `archive`, `social-summary` | ADMIN | Publicar (desde `DRAFT`/`IN_REVIEW`), despublicar, archivar y generar difusión; limpian programación |
| DELETE | `/admin/articles/{id}` | ADMIN | Eliminar |
| GET | `/admin/articles/{id}/revisions` | ADMIN / EDITOR | Historial (el `EDITOR`, solo de sus artículos) |
| POST | `/admin/articles/{id}/revisions/{revisionId}/restore` | ADMIN / EDITOR | Restaurar versión (el `EDITOR`, solo en sus borradores) |
| PUT/PATCH/DELETE | `/admin/articles/{id}/cover` | ADMIN / EDITOR | Portada: subir, metadatos y quitar; el `EDITOR`, solo en sus borradores |
| GET | `/admin/dashboard` | ADMIN / EDITOR | Resumen editorial (contadores y hasta 5 por lista); el `EDITOR` limitado a sus artículos |
| GET | `/admin/audit` | ADMIN | Registro de auditoría paginado |
| GET | `/admin/categories` | ADMIN / EDITOR | Catálogo para el desplegable del editor |
| POST/PUT/DELETE | `/admin/categories…` | ADMIN | Gestionar categorías |
| GET/POST/PUT/DELETE | `/admin/bands…`, `/admin/tags…` | ADMIN | Gestionar bandas y etiquetas |
| GET/POST/DELETE | `/admin/users/invitations…` | ADMIN | Invitaciones de redactor: listar pendientes, crear (envío SMTP opcional o enlace manual) y revocar |
| CRUD | `/admin/users…`, `/admin/users/{id}/password` | ADMIN | Perfiles de redactor: listado, edición de datos/estado, contraseña y borrado con guardas (`USER-001`…`USER-006`); el alta directa ya no existe |
| CRUD / sync | `/admin/releases…`, `/admin/concerts…` | ADMIN | Radar de lanzamientos y agenda editorial |
| GET | `/admin/press-contacts` | ADMIN | Contactos de prensa |

Endpoint público de previsualización, sin autenticación:

| Método | Ruta | Descripción |
|---|---|---|
| GET | `/preview/{token}` | `ArticleDetail` del artículo en cualquier estado; `Cache-Control: no-store` y `X-Robots-Tag: noindex, nofollow`; `404 PREV-001` si el token no existe o fue revocado |

La autorización por rol está en `SecurityConfig`: `GET /api/v1/admin/categories`,
`/api/v1/admin/articles/**` y `GET /api/v1/admin/dashboard` admiten `ADMIN` y `EDITOR`, y el
resto de `/api/v1/admin/**` exige `ADMIN`. Dentro de artículos, `AdminArticleService` aplica
propiedad y estado: un `EDITOR` solo ve y edita sus propios borradores y consulta en solo
lectura sus artículos en revisión, publicados o archivados (en `IN_REVIEW` la edición
responde `403 AUTH-003`); publicar, despublicar, archivar, programar, eliminar y difundir
exige `ADMIN`. `ScheduledPublishingService.publishDue()` publica cada minuto
(`PUBLISHING_CHECK_INTERVAL`, desactivable con `PUBLISHING_ENABLED`) los artículos con
`scheduled_at` vencido, fijando `publishedAt = scheduledAt` y auditando como «Sistema».
`JwtAuthenticationFilter` relee el usuario en cada petición, exige `ACTIVE` y toma el rol
actual de la base de datos, de modo que desactivar o eliminar un perfil invalida su token al
instante (`401 AUTH-004`).

El alta y la edición de artículos reciben `bandNames`/`tagNames` escritos a mano. El
servicio resuelve cada nombre contra la ficha existente (sin distinguir mayúsculas) o la
crea con un slug único; así se conserva la página pública `/bands/{slug}` sin obligar a
la redacción a pasar antes por una pantalla de taxonomía, que ya no existe en el panel.

**Entrega — M3:**

| Método | Ruta | Descripción |
|---|---|---|
| GET | `/feed.xml` | RSS 2.0 global: últimos 30 artículos publicados, sin filtro por categoría |
| GET | `/sitemap.xml` | Generado desde artículos publicados, `/lanzamientos`, agenda y páginas estáticas, con imagen `hero` |
| GET | `/robots.txt` | Reglas de rastreo y referencia al sitemap |
| GET | `/actuator/health` | Liveness/readiness |

El único feed es el global; Caddy responde `301` de `/categorias/*/feed.xml` a `/feed.xml`.
El sitemap no publica URLs `/categorias/*`. La web resuelve los redirects heredados de
`/categorias/:slug` y `/radar` en el cliente.

El `openapi.yaml` es la fuente de verdad: genera los delegates del backend **y** el cliente TypeScript de Angular. Un solo contrato, cero DTOs duplicados a mano.

---

## 5. Frontend

### 5.1 Estructura

```
web/src/app/
├── core/
│   ├── api/          # modelos, ArticleApiService, ReleaseApiService, ConcertApiService, API_BASE_URL
│   ├── auth/         # adminGuard, adminOnlyGuard e interceptor
│   ├── seo/          # SeoService (title, meta, canonical, OG, JSON-LD), SITE_URL
│   └── format.ts
├── layout/           # header con buscador y navegación estática (Inicio · Noticias · Lanzamientos · Agenda), footer, esqueleto de carga
├── features/
│   ├── admin/        # login, layout, dashboard, artículos, editor, radar, agenda, contactos, users (redactores), invitations, audit y cuenta
│   ├── agenda/       # agenda pública + resolvers
│   ├── articles/     # tarjeta, Noticias, detalle, resolvers
│   ├── bands/        # ficha de banda + resolver
│   ├── home/         # portada + resolver
│   ├── preview/      # previsualización pública con token (/previsualizacion/:token)
│   ├── releases/     # Lanzamientos: tabla, filtro de género, paginación y resolver
│   ├── search/       # búsqueda + resolver
│   ├── static/       # sobre, contacto, privacidad y aviso legal (prerender)
│   └── not-found/
├── app.routes.ts
└── app.routes.server.ts
```

- Rutas lazy por feature; `resolve` entrega los datos y `withComponentInputBinding()` los
  convierte en `input.required` del componente.
- La navegación es estática (Inicio · Noticias · Lanzamientos · Agenda). `/articulos`
  (Noticias) lista todos los artículos publicados sin filtrar por categoría; `/lanzamientos`
  muestra la tabla completa del radar editorial y `/agenda` la agenda de conciertos.
- Las rutas heredadas se resuelven con `RedirectFunction`: `/categorias/lanzamientos` →
  `/lanzamientos` (convierte `page` 0-based en `pagina` 1-based y descarta `mes`), cualquier
  otra `/categorias/:slug` → `/articulos` conservando `page` y el resto de parámetros, y
  `/radar` → `/lanzamientos`.
- Las navegaciones cliente que tardan más de 180 ms muestran un **esqueleto de carga**
  (`layout/page-skeleton`) con la forma del destino (tarjetas, tabla o artículo); se
  desactiva en `/admin`, que ya tiene estados de carga propios.
- Estado con **signals**; RxJS solo para HTTP y eventos.
- `OnPush` en todos los componentes.
- `authInterceptor` adjunta el `Bearer` solo a endpoints privados, refresca una vez si ha
  caducado y redirige al login si falla.
- En el panel, `AuthService.isAdmin` decide la navegación (el `ADMIN` ve Inicio, Artículos,
  Radar, Agenda, Contactos, Redactores, Auditoría y Cuenta; el `EDITOR`, Inicio, Mis
  artículos y Cuenta) y `adminOnlyGuard` redirige a `/admin/articulos` si un redactor intenta
  abrir `radar`, `agenda`, `contactos`, `redactores` o `auditoria`. `/admin` es el resumen
  editorial y destino por defecto tras el login; `/admin/invitar/:token` y
  `/previsualizacion/:token` son páginas públicas (la segunda con `noIndex`).

### 5.2 SSR y SEO

- `@angular/ssr` con **`RenderMode.Server`** en las rutas que dependen de datos: el contenido
  cambia con cada publicación (`/`, `/articulos`, `/articulos/:slug`, `/lanzamientos`,
  `/agenda`, `/bandas/:slug`, `/buscar`). `/sobre`, `/contacto`, `/privacidad` y
  `/aviso-legal` usan **`RenderMode.Prerender`** porque son estáticas y no necesitan la API
  en build.
- `SeoService` aplica por ruta: `<title>`, `description`, `canonical`, Open Graph, Twitter Card
  y JSON-LD (`WebSite`/`SearchAction`, `NewsArticle`, `ItemList`, `BreadcrumbList`). El
  canonical de Noticias conserva `?page=N` (la página 0 lo omite) y el de Lanzamientos
  conserva `genero` y `pagina` (1-based) cuando están presentes.
- Búsqueda, agenda filtrada, 404 y 410 llevan `noindex,follow` y no publican canonical.
- La API genera `/sitemap.xml`, `/robots.txt` y el único RSS global `/feed.xml`; Caddy los
  publica en la raíz del dominio y responde `301` de `/categorias/*/feed.xml` a `/feed.xml`.
  El sitemap incluye `/lanzamientos` y la agenda y excluye `/categorias/*`.
- `RESPONSE_INIT` fija el status HTTP real (404/410) en la respuesta SSR.
- `SITE_BASE_URL` inyecta el origen público para canonical y OG; en el navegador se deduce
  de `location` y en build alimenta el HTML prerenderizado.
- `<h1>` único, jerarquía de encabezados correcta, `alt` obligatorio (validado en el admin),
  `lang="es"`.

### 5.3 Diseño

- Tema oscuro por defecto, tokens en CSS (`--blood`, `--ink`, `--surface`, `--bone`, `--muted`).
- Tailwind 4 para todo el sitio público. PrimeNG, si entra, será solo para el admin de M2.
- Una sola tipografía de titular (condensada) + una de texto. Sin mezclar Bootstrap.

---

## 6. Contenido

- Editor **Markdown** en el admin con vista previa.
- El backend renderiza a HTML (`commonmark-java`) y **sanea** (OWASP Java HTML Sanitizer) antes de guardar `body_html`.
- El frontend muestra HTML ya renderizado: SSR rápido, sin librería de Markdown en el bundle.
- Autoguardado a los 2,5 s de inactividad → `article_revisions`.
- Subida de imágenes: valida MIME real (no extensión), tamaño ≤ 10 MB, genera `thumb` (480 px) y `hero` (1600 px) en WebP.

---

## 7. Seguridad

- Access token JWT (15 min) en **memoria**; refresh token (30 días por defecto) en cookie `HttpOnly; SameSite=Lax; path=/api/v1/auth`, `Secure` en producción, hash SHA-256 en BD.
- Rotación de refresh token y revocación en logout.
- Autorización por rol (`ADMIN` / `EDITOR`) en `SecurityConfig` y reglas de propiedad/estado
  en `AdminArticleService`. `JwtAuthenticationFilter` relee el usuario en cada petición y
  exige `ACTIVE`, por lo que desactivar o eliminar un perfil invalida el access token al
  instante (`401 AUTH-004`); desactivar o restablecer contraseña revoca los refresh tokens.
- BCrypt (coste 12) para contraseñas.
- Invitaciones de redactor: token aleatorio de 32 bytes guardado solo como SHA-256, 72 h de
  validez, un solo uso, revocación y bloqueo pesimista al aceptar; el alta directa con
  contraseña por parte del administrador ya no existe. El envío SMTP es opcional.
- Enlaces de previsualización: token de 32 bytes con SHA-256 en BD, revocables, respuesta
  pública con `Cache-Control: no-store` y `X-Robots-Tag: noindex, nofollow`, y página web
  con `meta robots` `noindex,follow`.
- Auditoría en `audit_log` de acciones de artículos, perfiles e invitaciones con instantánea
  del actor; consulta solo `ADMIN`.
- CORS cerrado a los orígenes configurados (`CORS_ALLOWED_ORIGINS` o `SITE_BASE_URL`), con credenciales y lista explícita; `*` prohibido.
- CSRF desactivado: la autenticación viaja en `Authorization` y la cookie de refresco es `HttpOnly` y `SameSite=Lax`, así que no se envía en peticiones cruzadas.
- Rate limiting en login y en escritura (`bucket4j`), con buckets por IP y por IP + email y
  un bucket separado por cuenta (`2fa:<email>`) para los códigos 2FA.
- **Verificación en dos pasos (2FA) implementada**: TOTP estándar RFC 6238 (SHA1, 6 dígitos,
  30 s, ventana ±1) compatible con Ente Auth; secreto cifrado con AES-256-GCM y códigos de
  recuperación HMAC-SHA256 de un solo uso; reto JWT de 5 min con `purpose: "2fa"`; reset por
  administrador y limpieza con el restablecimiento de emergencia de contraseña.
- CSP, HSTS, `X-Content-Type-Options`, `Referrer-Policy`.
- Secretos por entorno (`JWT_SECRET`, `TOTP_ENCRYPTION_KEY`); `gitleaks` en CI.
- Dependabot + GitHub Secret Scanning.

---

## 8. Infra y entrega

**Local**: `docker compose up` → Postgres + API + web SSR + Caddy. Datos de ejemplo por Flyway (`R__seed.sql`) en perfil `dev`.

**CI (GitHub Actions)**
- `api.yml`: `mvn -B verify` con Testcontainers + JaCoCo + build de imagen GHCR.
- `web.yml`: `npm ci`, tests, build SSR, e2e + axe + Lighthouse y build de imagen GHCR.
- `deploy.yml` (repo de deploy): valida Compose/Caddyfile/ShellCheck y, por
  `workflow_dispatch`, despliega por SSH con healthchecks, smoke test y rollback.

**Producción**
- VPS Ubuntu/Debian con Docker Compose. Solo Caddy publica 80/443; PostgreSQL, API y web
  quedan en redes internas.
- Imágenes de GHCR (`latest` + SHA). El servidor no compila.
- Caddy con TLS automático de Let's Encrypt, redirección `www` → apex, HSTS, CSP y
  cabeceras de seguridad.
- Secretos en `.env.prod` (600, gitignored), generado por `ops/generate-env.sh`.
- `pg_dump` + volumen de medios empaquetados y cifrables con age; timer diario, retención
  de 14 días y restauración probada con `ops/restore-backup.sh`.
- Healthcheck cada 2 minutos con alertas por webhook; logs JSON rotados por Docker.
- Hardening: UFW, fail2ban, unattended-upgrades, SSH por clave y contenedores sin
  privilegios.
- Cloudflare/R2 son opcionales; la implementación actual sirve medios desde el volumen
  local y no depende de CDN.

El runbook completo está en [`06-produccion.md`](./06-produccion.md).

---

## 9. Backlog priorizado

| Fase | Contenido | Estimación | Criterio de aceptación |
|---|---|---|---|
| **M0 Fundaciones** ✅ | Maven+Angular, Docker Compose, Flyway base, OpenAPI, CI, `/actuator/health` | 2–3 días | `docker compose up` deja el entorno listo; CI en verde en el primer push |
| **M1 Lectura** ✅ | Entidades, migraciones, endpoints públicos, home/listado/detalle/búsqueda, seed | 2 semanas | Contenido de ejemplo navegable con datos reales y filtros |
| **M2 Redacción** ✅ | Auth con roles, verificación en dos pasos (2FA TOTP) compatible con Ente Auth, invitaciones de redactor, flujo borrador → revisión → publicado con programación, previsualización, auditoría y resumen editorial, CRUD, editor Markdown, portada por artículo, revisiones | 2 semanas | Publicar un artículo con su portada sin tocar la BD; un redactor solo redacta sus borradores y los envía a revisión |
| **M3 SEO** ✅ | Sitemap, robots, RSS global, JSON-LD, prerender selectivo, 404/410 ya en M1 | 1 semana | Rich Results válidos; sitemap enviado a Search Console |
| **M4 Calidad** ✅ | Testcontainers, cobertura, e2e Playwright, a11y AA, Lighthouse | 1 semana | Cobertura de servicios > 70 %, Lighthouse ≥ 90/95, 0 violaciones axe |
| **M5 Producción** | VPS, dominio, TLS, backups, monitorización, RGPD | 1 semana | Infraestructura implementada y validada; falta el despliegue real con VPS/dominio y backup restaurado en producción |
| **M6 Crecimiento** | Newsletter doble opt-in, más roles, comentarios, relacionadas | según demanda | — |

Total MVP: **~250–350 h**.

---

## 10. Costes

| Concepto | Coste |
|---|---|
| Dominio `.com` | 10–15 €/año |
| VPS Hetzner CX22 | ~4–5 €/mes |
| Cloudflare R2 (imágenes) | 0 € hasta 10 GB |
| Cloudflare CDN/DNS | 0 € |
| Email transaccional (Brevo) | 0 € hasta 300/día |
| **Total** | **~6 €/mes + dominio** |

Arranque sin coste: Vercel/Cloudflare Pages + Neon + Render free (ya usas Railway/Render, así que te es familiar). Los free tiers no tienen backups serios: no metas contenido real sin exportar la BD.

---

## 11. Riesgos

| Riesgo | Mitigación |
|---|---|
| El SSR con prerender dinámico se complica | Empezar con `RenderMode.Server` + caché y optimizar después |
| Scope creep (comentarios, newsletter, foro) | M6 cerrado hasta publicar M5 |
| Contenido jurídico (fuentes, imágenes) | Citar siempre la fuente; imágenes propias o con licencia; aviso legal y privacidad desde M5 |
| Abandono por fatiga de proyecto largo | Publicar el sitio en M3, antes de M4/M5 |
