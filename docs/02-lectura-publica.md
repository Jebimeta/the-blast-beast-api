# M1 — Lectura pública

> Estado: actualizado el 2026-12-23. Este documento describe lo que hay construido, no lo
> que se planea.

## Alcance

Un visitante puede leer el portal completo sin autenticarse: portada, Noticias,
Lanzamientos, Agenda, detalle, fichas de banda y búsqueda. Todo se renderiza en servidor y
se hidrata en cliente. Las categorías se conservan como etiquetas internas del editor y
visuales en las tarjetas, no como secciones públicas.

Fuera de M1: autenticación, redacción, medios, RSS y sitemap.

## Modelo de datos implicado

```
users ──< articles >── categories
             │
             ├──< article_bands >── bands
             └──< article_tags  >── tags
```

- `articles.status`: `DRAFT | PUBLISHED | ARCHIVED`.
- `articles.search_vector`: columna generada `tsvector` en español, índice GIN.
- `articles.reading_minutes` se persiste; el seed ya trae valores realistas.

## Endpoints

### `GET /api/v1/articles`

Listado paginado.

| Parámetro | Tipo | Por defecto | Notas |
|---|---|---|---|
| `page` | int ≥ 0 | 0 | Valores negativos se normalizan a 0 |
| `size` | int 1–50 | 12 | Se recorta al máximo |
| `category` | slug | — | Filtro por categoría |
| `tag` | slug | — | Filtro por etiqueta |
| `band` | slug | — | Filtro por banda |
| `q` | texto | — | Búsqueda full-text |
| `sort` | enum | `latest` | `latest`, `oldest`, `relevance` |

Respuesta:

```json
{
  "content": [ { "id": 1, "slug": "…", "title": "…", "excerpt": "…",
                 "category": { "slug": "conciertos", "name": "Conciertos" },
                 "authorName": "Redacción Blast Beast",
                 "publishedAt": "2026-11-05T09:47:24.747737Z",
                 "readingMinutes": 4,
                 "bands": [ { "slug": "metallica", "name": "Metallica" } ],
                 "tags": [ { "slug": "giras", "name": "Giras" } ] } ],
  "page": 0, "size": 6, "totalElements": 8, "totalPages": 2,
  "first": true, "last": false
}
```

Solo aparecen artículos `PUBLISHED`. Los filtros se combinan con `AND`. El parámetro
`category` sigue disponible en la API, pero la web pública ya no lo usa para separar
secciones: `/articulos` (Noticias) reúne todos los artículos publicados y muestra la
categoría solo como etiqueta.

### `GET /api/v1/articles/featured`

Devuelve los cinco artículos publicados más recientes como `ArticleSummary[]`.

### `GET /api/v1/articles/{slug}`

- `200` con `ArticleDetail` (`bodyHtml`, `updatedAt`, SEO opcional).
- `404 ARTICLE_NOT_FOUND` si no existe o está en `DRAFT`.
- `410 ARTICLE_NOT_PUBLISHED` si está `ARCHIVED`.

El 410 es deliberado: la URL existió y no debe devolver un 404 genérico.

### `GET /api/v1/categories`

Categorías ordenadas con `articleCount` calculado sobre publicados. La web pública ya no
carga este catálogo para navegar: las categorías solo se muestran como etiqueta en tarjetas
y detalle.

### `GET /api/v1/releases`

Listado público de lanzamientos visibles (`hidden = false`) con fecha de hoy o posterior en
`Europe/Madrid`, ordenado por fecha y título ascendentes. El día del lanzamiento sigue
visible y desaparece de la tabla al día siguiente; las facetas globales de género y tipo,
`totalElements`/`totalPages`, la paginación y los filtros se calculan solo sobre esos
lanzamientos vigentes. El histórico (pasados y ocultos) se conserva en
`/api/v1/admin/releases`. Acepta `genre`, `type` (`album`, `ep`, `single`, `live`,
`compilation`), `page` 0-based y `size` (50 por defecto, máximo 100). No tiene filtro
mensual: la sección `/lanzamientos` muestra la tabla de vigentes con un desplegable de
género («Todos» por defecto), la columna «Tipo» visible y paginación propia de 6 en 6. La
API mantiene `type` y las facetas de tipo para otros clientes, pero la web no ofrece filtro
de formato.
`GET /api/v1/releases/calendar.ics?months=6` genera el calendario iCalendar con los
lanzamientos visibles desde hoy dentro del horizonte indicado.

El filtro `genre` y las facetas usan un catálogo cerrado de **16 géneros** (`ReleaseGenre`):

| Slug | Etiqueta |
|---|---|
| `heavy-metal` | Heavy Metal |
| `hard-rock` | Hard Rock |
| `power-metal` | Power Metal |
| `metal-progresivo` | Metal Progresivo |
| `metal-sinfonico` | Metal Sinfónico |
| `thrash-metal` | Thrash Metal |
| `death-metal` | Death Metal |
| `black-metal` | Black Metal |
| `doom-metal` | Doom Metal |
| `groove-metal` | Groove Metal |
| `nu-metal` | Nu Metal |
| `metalcore` | MetalCore |
| `metal-industrial` | Metal Industrial |
| `folk-metal` | Folk Metal |
| `metal-gotico` | Metal Gótico |
| `grindcore` | GrindCore |

`genre` acepta el slug o la etiqueta, sin distinguir mayúsculas ni acentos. Se mantienen como
alias los slugs heredados `progressive-metal` → `metal-progresivo`, `symphonic-metal` →
`metal-sinfonico` y `progressive-death-metal` → `death-metal`. Las facetas devuelven siempre
el slug como `value` y la etiqueta canónica como `label`. El alta y la edición editorial
(`/api/v1/admin/releases`) exigen un género del catálogo o vacío; cualquier otro valor
responde `400 GEN-001`. La migración `V5__normalize_release_genres.sql` normaliza los datos
existentes de forma idempotente.

### `GET /api/v1/bands/{slug}`

Banda con país, año de formación, género, enlaces y sus artículos publicados.

### `GET /api/v1/search?q=`

Atajo de `/articles?q=…&sort=relevance`. Exige al menos dos caracteres; si no,
`400 VALIDATION_ERROR`.

La consulta usa `plainto_tsquery('spanish', :q)` y ordena por `ts_rank`. Los filtros de
categoría, etiqueta y banda también aplican.

## Seed de desarrollo

`src/main/resources/db/dev/R__seed.sql` se aplica con los perfiles `dev` y `local`:

- 4 categorías: Noticias, Conciertos, Lanzamientos, Entrevistas (etiquetas internas/visuales).
- 8 noticias publicadas con cuerpo HTML, bandas y etiquetas.
- 1 borrador y 1 archivada para probar 404 y 410.
- 6 bandas (Metallica, Judas Priest, Opeth, Gojira, Sabaton, Nightwish) con enlaces.
- 18 lanzamientos vigentes (uno con fecha de hoy, tres páginas de 6) y 1 ya pasado, con
  géneros del catálogo (entre ellos `Thrash Metal`, `Metal Progresivo`, `Death Metal`,
  `Heavy Metal`, `Power Metal`, `Metal Sinfónico`, `Hard Rock` y `Metal Gótico`; `Doom Metal`
  solo en el pasado). El lanzamiento pasado solo se muestra en el panel editorial.

Es un script repetible (`R__`): se reejecuta cuando cambia y deja la base en el mismo estado.
Ningún perfil de producción lo carga.

La agenda de ejemplo la siembra `DevConcertSeeder` (perfiles `dev` y `local`) cuando la
tabla de conciertos está vacía y Ticketmaster no está configurado (desactivado o sin clave):
18 conciertos demo que ocupan tres páginas de 6 en `/agenda`. Si `TICKETMASTER_ENABLED=true`
y `TICKETMASTER_API_KEY` tiene valor, el seeder se omite.

## Frontend

| Ruta | Resolver | Datos |
|---|---|---|
| `/` | `homeResolver` | destacados, últimas 6 |
| `/articulos` | `articleListResolver` | todas las noticias publicadas, página de 9, orden fijo |
| `/lanzamientos` | `releasesResolver` | lanzamientos vigentes (hoy en adelante), desplegable de género `genero` («Todos» + 16 géneros), columna «Tipo», `pagina` 1-based (6 por página) |
| `/articulos/:slug` | `articleDetailResolver` | detalle o `{ status: 404/410 }` |
| `/bandas/:slug` | `bandResolver` | banda o `{ status: 404 }` |
| `/agenda` | `agendaResolver` | agenda pública con filtros por género, ciudad, banda y fecha |
| `/buscar` | `searchResolver` | resultados de 12 en 12 |

Redirects heredados: `/categorias/lanzamientos` → `/lanzamientos` (convierte `page` 0-based
en `pagina` 1-based y descarta `mes`), cualquier otra `/categorias/:slug` → `/articulos`
conservando `page` y el resto de parámetros, y `/radar` → `/lanzamientos`. Caddy responde
`301` de `/categorias/*/feed.xml` a `/feed.xml`.

Detalles de implementación:

- `withComponentInputBinding()`: los resolvers entregan `input.required`.
- La navegación es estática (Inicio · Noticias · Lanzamientos · Agenda): no hay store de
  categorías ni carga inicial que dependa de la API.
- `PAGE_SIZE = 9` en Noticias; Lanzamientos usa `RELEASES_PAGE_SIZE = 6` y la agenda `PAGE_SIZE = 6`; la búsqueda usa 12.
- En Lanzamientos, `genero` y `pagina` (1-based) viven en query params; en Noticias los
  query params son `page` (0-based, se omite en la primera página) y `tag` (slug normalizado
  que se envía a la API). Las etiquetas del detalle enlazan a `/articulos?tag=<slug>`; el
  listado muestra un chip con la etiqueta activa, «Quitar filtro», un estado vacío propio y
  conserva `tag` al paginar. Son enlazables y sobreviven a la recarga. El parámetro heredado
  `tipo` se ignora en la web.
- En Lanzamientos, el género es un `<select id="releases-genre">` con «Todos» (valor vacío)
  por defecto y los 16 géneros del catálogo declarado en `RELEASE_GENRES`; no hay filtro de
  formato: el tipo se muestra como etiqueta en la columna «Tipo» de la tabla. Al cambiar el
  filtro se vuelve a la página 1; la descripción SEO usa la etiqueta canónica
  (`releaseGenreLabel`) y el canonical conserva género y página.
- Las páginas fuera de rango muestran un estado propio con botón para volver a la primera
  página.

## SEO y códigos de estado

- `SeoService` centraliza title, description, canonical, OG, Twitter y JSON-LD. En Noticias
  el canonical es `/articulos` (o `?page=N`, y `?tag=<slug>` si hay etiqueta activa, que
  también adapta título y descripción); en Lanzamientos conserva `genero` y `pagina`; ambos
  publican `BreadcrumbList`, y Lanzamientos añade `ItemList`.
- `noindex,follow` en búsqueda, agenda filtrada, 404 y 410; sin canonical en esas páginas.
- `RESPONSE_INIT` fija el status HTTP real en SSR (`404`/`410`), no solo el contenido.
- `SITE_BASE_URL` construye canonical y OG absolutos en SSR.

Verificado con `curl` contra Caddy en `:8088`:

| Ruta | Status |
|---|---|
| `/` | 200 |
| `/articulos` | 200 |
| `/lanzamientos` | 200 |
| `/agenda` | 200 |
| `/buscar?q=gira` | 200 |
| `/bandas/opeth` | 200 |
| `/articulos/metallica-anuncia-gira-europea-2027` | 200 |
| `/articulos/articulo-archivado` | 410 |
| `/articulos/no-existe` | 404 |
| `/bandas/no-existe` | 404 |
| `/ruta-inexistente` | 404 |

Los redirects heredados (`/categorias/noticias?page=1` → `/articulos?page=1`,
`/categorias/lanzamientos` → `/lanzamientos`, `/categorias/conciertos` → `/articulos`,
`/radar` → `/lanzamientos`) y el `301` de `/categorias/*/feed.xml` a `/feed.xml` se
comprueban en el e2e.

## Pruebas

- `ArticleServiceTest`: 11 tests (paginación, defaults, destacados, detalle, 404/410,
  búsqueda y validación).
- `ReleaseIT`: 5 tests de integración (listado público desde hoy con facetas canónicas y
  paginación, exclusión de pasados y ocultos en listado/facetas/calendario, filtro por
  slug, etiqueta y alias heredados, calendario ICS, CRUD editorial con histórico y
  validaciones, incluido género inválido `GEN-001`).
- `PingControllerTest`: 1 test.
- Frontend: 33 ficheros, 169 tests unitarios (Noticias, Lanzamientos con desplegable de
  género y tabla con tipo, portada, agenda, resto de páginas y servicios, y las páginas de la
  sección 6: resumen editorial, auditoría, invitaciones, previsualización y editor).

Cubierto en M4: Testcontainers, e2e Playwright y auditoría a11y. Ver
[`05-calidad.md`](./05-calidad.md).
