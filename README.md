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
| POST | `/api/v1/auth/login` | Email + contraseña; access token en el body y refresco en cookie |
| POST | `/api/v1/auth/refresh` | Rota el refresco y emite un access token nuevo |
| POST | `/api/v1/auth/logout` | Revoca el refresco y borra la cookie |
| GET | `/api/v1/auth/me` | Usuario autenticado |
| POST | `/api/v1/auth/password` | Cambia la contraseña del usuario autenticado y revoca sus sesiones |

El panel usa `/api/v1/admin/**` (artículos, revisiones, portada, perfiles, taxonomías,
radar, agenda y contactos) y `/api/v1/admin/articles/preview`. Todo exige
`Authorization: Bearer`: `GET /api/v1/admin/categories` y `/api/v1/admin/articles/**`
admiten `ADMIN` y `EDITOR`, y el resto exige `ADMIN`. Un `EDITOR` solo ve y edita sus
propios borradores y consulta en solo lectura sus artículos publicados o archivados; no
publica, despublica, archiva, elimina ni genera difusión social.
`POST /api/v1/admin/articles/{id}/social-summary` (solo `ADMIN`) genera textos editables
para redes sociales; nunca publica, solo devuelve las variantes al panel.

- El access token dura 15 minutos y vive solo en memoria del navegador.
- El refresh token es opaco, se guarda hasheado y rota en cada uso. La reutilización de un
  token revocado invalida toda su familia.
- El login limita los fallos por IP y por IP + email (`AUTH_LOGIN_*`). Al superar el
  límite responde `429` con `Retry-After`.
- La contraseña se cambia en `/admin/cuenta`. Si se pierde el acceso, el script
  `ops/reset-admin-password.sh` del repo de despliegue la restablece sin correo.
- Las imágenes se guardan en disco tras `StorageService` y se generan variantes WebP
  `thumb` (480 px) y `hero` (1600 px). La API pública expone `cover.variants` y el
  frontend elige la adecuada.
- Markdown: commonmark + tablas GFM + autolinks, saneado con la lista blanca de OWASP.
- Cada actualización guarda una revisión restaurable.

### Perfiles y roles

- `ADMIN` ve y gestiona todo el panel, incluidos los perfiles de redactor.
- `EDITOR` solo accede a «Mis artículos» y «Cuenta»; los límites se aplican también en la
  API (`403`).
- Gestión de perfiles (solo `ADMIN`): `GET/POST /api/v1/admin/users`,
  `PUT/DELETE /api/v1/admin/users/{id}` y `POST /api/v1/admin/users/{id}/password`. El alta
  crea siempre un `EDITOR` `ACTIVE` y `PUT` no cambia el rol. Errores: `USER-001` (perfil
  inexistente), `USER-002` (correo duplicado), `USER-003` (acción sobre el propio perfil),
  `USER-004` (administrador protegido), `USER-005` (perfil con artículos o revisiones) y
  `USER-006` (último administrador activo).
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

Es un perfil `ADMIN`; los redactores (`EDITOR`) se crean desde `/admin/redactores`.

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

Flyway aplica las migraciones `V1`–`V5` en el primer arranque: 16 tablas de dominio,
`flyway_schema_history`, extensión `pg_trgm`, búsqueda full-text en español sobre
`articles.search_vector`, las cuatro categorías base que usa el editor (`V4`) y la
normalización idempotente del catálogo de géneros del radar (`V5`). No hay
`ddl-auto: update`.

## Tests

```bash
./mvnw verify
```

**Tests unitarios** (Surefire, sin base de datos): 93 tests con JUnit 5, AssertJ y Mockito
sobre servicios, mappers y controladores (incluido `ReleaseGenreTest` con el catálogo de 16
géneros, alias y validación).

**Tests de integración** (Failsafe, PostgreSQL real): 85 tests en `src/test/java/com/theblastbeast/it`
que arrancan un contenedor `postgres:17-alpine` con Testcontainers, aplican Flyway y prueban
la API completa vía HTTP: lectura pública, autenticación y rotación de refrescos, cambio de
contraseña y bloqueo por intentos, CRUD editorial con revisiones, taxonomía, medios con
variantes WebP, perfiles de redacción y roles (`AdminUserIT`, 6 tests: alta, filtros,
actualización, validaciones, desactivación con invalidación inmediata de sesión,
restablecimiento de contraseña, guardas de borrado/desactivación y `403` de un redactor),
límites del rol `EDITOR` (`EditorRoleIT`, 4 tests: solo artículos propios, edición de
borradores con portada, `403` en acciones editoriales y control total del administrador),
lanzamientos (listado público desde hoy con facetas, totales y paginación sobre los
vigentes; filtros por slug y etiqueta, alias heredados y género editorial validado; el
histórico sigue en el panel), agenda, resumen social y sitemap/robots/feed global.

**Cobertura** (JaCoCo): el build falla si la cobertura de líneas de
`com.theblastbeast.service` baja del 70 %. El informe se genera en `target/site/jacoco/`.
Cobertura actual: **93,5 % de líneas** (1747/1868) y 73,4 % de ramas (475/647).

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
| `STORAGE_LOCAL_ROOT` | no | Directorio de medios (`./data/media` por defecto) |
| `STORAGE_PUBLIC_BASE_URL` | sí | URL pública de medios (`https://dominio/media`) |
| `ADMIN_EMAIL` / `ADMIN_PASSWORD` | no | Bootstrap del primer ADMIN si no hay usuarios |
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
- [M2 — Redacción: auth, CRUD, medios, revisiones y panel](./docs/03-redaccion.md)
- [M3 — SEO técnico: sitemap, robots, RSS, JSON-LD y prerender selectivo](./docs/04-seo.md)
- [M4 — Calidad: Testcontainers, cobertura, e2e, accesibilidad y rendimiento](./docs/05-calidad.md)
- [M5 — Producción: VPS, TLS, backups, monitorización y RGPD](./docs/06-produccion.md)

## Roadmap

- [x] **M0** Fundaciones: contrato, Flyway, seguridad base, ProblemDetail, Docker, CI
- [x] **M1** Lectura pública: artículos, categorías, bandas, búsqueda full-text, seed
- [x] **M2** Redacción: JWT con refresh en cookie HttpOnly, perfiles con rol (`ADMIN`/`EDITOR`), CRUD, medios, revisiones y difusión en redes
- [x] **M3** SEO: sitemap, robots, RSS, JSON-LD y prerender selectivo
- [x] **M4** Calidad: Testcontainers, JaCoCo, Playwright, axe AA y Lighthouse
- [ ] **M5** Producción: infraestructura, TLS, backups y monitorización implementados y
  validados en local; falta el despliegue real (VPS, dominio, SSH y datos legales)

En producción la API se ejecuta con `SPRING_PROFILES_ACTIVE=prod`, sin seed, con
`ddl-auto: validate`, Flyway activo y springdoc desactivado. El stack completo, los
secretos y el runbook están en
[`docs/06-produccion.md`](./docs/06-produccion.md).

## Licencia

MIT
