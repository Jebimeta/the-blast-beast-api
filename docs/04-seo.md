# M3 — SEO técnico y sindicación

> Estado: actualizado el 2026-12-23. Este documento describe lo que hay construido, no lo
> que se planea.

## Alcance

M3 añade la capa que hace el portal rastreable y sindicable sin depender de servicios
externos:

- `sitemap.xml` con URLs absolutas, `lastmod` e imagen de portada.
- `robots.txt` dinámico que bloquea el panel y la API.
- RSS 2.0 global, con el HTML completo y saneado de cada artículo.
- JSON-LD `WebSite`/`Organization` con `SearchAction`, `NewsArticle`, `ItemList` de agenda y
  Lanzamientos y `BreadcrumbList`.
- Páginas estáticas `/sobre`, `/contacto`, `/privacidad` y `/aviso-legal` prerenderizadas
  en build.
- Agenda pública `/agenda` y sección Lanzamientos (`/lanzamientos`) incluidas en el sitemap.
- Enlaces de descubrimiento del feed y del sitemap en el `<head>`.
- Fuera de índice las páginas privadas de la sección 6: la previsualización con token
  (`/previsualizacion/:token`, `noindex,follow`, con API `Cache-Control: no-store` y
  `X-Robots-Tag: noindex, nofollow`) y la aceptación de invitaciones
  (`/admin/invitar/:token`, `noindex,follow`). Ninguna entra en sitemap ni feed, y
  `robots.txt` no cambia: sigue bloqueando solo `/admin` y `/api/` (bloquear
  `/previsualizacion` impediría que los buscadores leyeran su `noindex`).

Fuera de M3: envío automático a Search Console, feeds por banda o etiqueta, AMP, `hreflang`
(el sitio es monolingüe) y despliegue en producción.

## Endpoints

Los recursos XML viven en la raíz del dominio, no bajo `/api/v1`, y son públicos:

| Método | Ruta | Descripción |
|---|---|---|
| GET | `/sitemap.xml` | Sitemap de URLs indexables |
| GET | `/robots.txt` | Reglas de rastreo y referencia al sitemap |
| GET | `/feed.xml` | RSS 2.0 global, últimos 30 artículos publicados |

Las antiguas rutas `/categorias/{slug}/feed.xml` ya no las sirve la API: Caddy responde
`301` a `/feed.xml`.

`SecurityConfig` permite estos `GET` sin autenticación. Caddy enruta estas rutas a la API
antes del catch-all del frontend; el resto del sitio sigue pasando por el SSR de Angular.

Todos los XML se generan a mano en `SitemapService` y `FeedService` con `XmlSupport`
(escape de texto, CDATA y fechas ISO-8601/RFC 1123). No se añaden dependencias ni se
contamina el contrato OpenAPI JSON.

## Sitemap

`SitemapService` incluye, en este orden:

| URL | `changefreq` | `priority` | `lastmod` |
|---|---|---|---|
| `/` | `hourly` | `1.0` | Actualización del artículo más reciente |
| `/articulos` | `daily` | `0.8` | Actualización del artículo más reciente |
| `/lanzamientos` | `daily` | `0.8` | Última actualización de un lanzamiento visible |
| `/agenda` | `daily` | `0.7` | Última actualización de un concierto próximo |
| `/sobre` | `monthly` | `0.4` | — |
| `/contacto` | `monthly` | `0.3` | — |
| `/privacidad` | `monthly` | `0.2` | — |
| `/aviso-legal` | `monthly` | `0.2` | — |
| `/bandas/{slug}` | `weekly` | `0.5` | — |
| `/articulos/{slug}` | `weekly` | `0.7` | `updatedAt` del artículo |

Reglas:

- Solo entran artículos `PUBLISHED`. Los borradores y archivados responden 404/410 y no
  deben indexarse.
- La agenda no tiene ficha de detalle pública: el sitemap solo publica `/agenda`. Su
  `lastmod` sale de los conciertos próximos (`startAt >= ahora`), visibles
  (`hidden = false`) y con estado distinto de `CANCELLED` o `ARCHIVED`, con un máximo de
  500 eventos consultados.
- No se publican URLs `/categorias/*`: las categorías son etiquetas internas y visuales, no
  secciones públicas. Los redirects legacy de `/categorias/:slug` y `/radar` los resuelve
  Angular en el frontend, no el sitemap.
- `/lanzamientos` se incluye siempre; su `lastmod` sale del lanzamiento visible actualizado
  más recientemente (si no hay ninguno, se omite). Solo entran lanzamientos visibles
  (`hidden = false`).
- Todas las URLs son absolutas y salen de `SITE_BASE_URL`; nunca rutas relativas.
- Si un artículo tiene portada, se añade la extensión de imágenes de Google con la
  variante `hero` en `<image:loc>`. El original no se publica.
- Las consultas usan `left join fetch` sobre la portada para evitar N+1.
- Sin artículos publicados, el sitemap sigue siendo válido y omite `lastmod`.

## Feeds RSS

`FeedService` genera un único RSS 2.0 global con los 30 artículos publicados más recientes
de todas las categorías, sin filtrar por sección.

Cada canal incluye:

- `title`, `link`, `description`, `language` (`es-ES`), `lastBuildDate` y `generator`.
- `atom:link` con `rel="self"` para que los agregadores sepan la URL canónica del feed.

Cada ítem incluye:

- `title`, `link`, `guid` permanente, `pubDate`, `dc:creator` y `category`.
- `description` con la entradilla.
- `content:encoded` con el HTML completo del artículo en CDATA. El HTML ya viene saneado
  por `MarkdownService`; el feed no vuelve a interpretar Markdown.
- `media:content` con la variante `hero`, tipo MIME y dimensiones.

Los feeds por categoría desaparecieron de la API y de `FeedService`. Las URLs antiguas
`/categorias/{slug}/feed.xml` las intercepta Caddy con un `301` hacia `/feed.xml`.

## Caché y ETag

- Sitemap y feed: `ETag` MD5 del cuerpo, `Cache-Control: max-age=300, public,
  s-maxage=600, stale-while-revalidate=86400`.
- `robots.txt`: `Cache-Control: max-age=3600, public`.
- Si `If-None-Match` coincide, la respuesta es `304 Not Modified` sin cuerpo.
- No hay caché en memoria en la API: el ETag evita transferir el cuerpo y una CDN puede
  absorber el resto. La generación es barata para el volumen actual.

## Frontend: metadatos y JSON-LD

`SeoService` centraliza todo lo que va en el `<head>`:

- `<title>`, `description` y canonical. En Noticias (`/articulos`) el canonical conserva
  `?page=N` (la página 0 omite `?page`) y `?tag=<slug>` cuando hay filtro por etiqueta, para
  no colapsar páginas distintas; el título y la descripción se adaptan a la etiqueta. En
  Lanzamientos (`/lanzamientos`) conserva `genero` y `pagina` (1-based) solo cuando están
  presentes.
- Open Graph (`og:site_name`, `og:locale`, `og:type`, `og:url`, `og:title`,
  `og:description`, `og:image`) y Twitter Card.
- En artículos: `article:published_time`, `article:modified_time`, `article:section` y
  `author`.
- `robots` con `index,follow` en contenido público y `noindex,follow` en búsqueda, agenda
  filtrada, 404, 410, previsualización con token (también en su estado de enlace no
  disponible) y aceptación de invitaciones. Las páginas no indexables no publican
  canonical.

JSON-LD (varios scripts gestionados por `id`, sin duplicados):

| Página | Esquema |
|---|---|
| Portada | `WebSite` + `Organization` con `SearchAction` a `/buscar?q=` |
| Detalle de artículo | `NewsArticle` con autor, sección, fechas, imagen y `mainEntityOfPage` |
| Noticias (`/articulos`) | `BreadcrumbList` Inicio → Noticias |
| Lanzamientos (`/lanzamientos`) | `BreadcrumbList` Inicio → Lanzamientos + `ItemList` de la página |
| Agenda | `ItemList` con los conciertos de la página y `BreadcrumbList` |
| Detalle de artículo y banda | `BreadcrumbList` con posiciones y URLs absolutas (en el detalle, Inicio → Noticias → titular) |

Descubrimiento del feed:

- `index.html` declara `/feed.xml` como `alternate`; no hay enlaces a feeds por categoría.
- El footer enlaza las páginas estáticas y su RSS copia el feed global al portapapeles.
- El botón «Suscribirse al feed» de Noticias copia la misma URL absoluta de `/feed.xml`;
  si el portapapeles no está disponible, ambos muestran la URL para copiarla a mano.

## Páginas estáticas y prerender selectivo

Rutas nuevas: `/sobre`, `/contacto`, `/privacidad` y `/aviso-legal`, con contenido propio y
el mismo layout público. La agenda (`/agenda`) y Lanzamientos (`/lanzamientos`) se renderizan
en servidor por petición porque dependen de la API.

`app.routes.server.ts` queda así:

| Ruta | Modo |
|---|---|
| `/sobre`, `/contacto`, `/privacidad`, `/aviso-legal` | `RenderMode.Prerender` |
| `/admin/**` (incluida `/admin/invitar/:token`) | `RenderMode.Client` |
| Resto (incluidas `/agenda`, `/lanzamientos` y `/previsualizacion/:token`) | `RenderMode.Server` |

El prerender de las cuatro páginas ocurre en `npm run build`. Como no dependen de datos
dinámicos y la navegación es estática (Inicio · Noticias · Lanzamientos · Agenda), el build
no necesita la API ni espera a que se carguen las categorías.

`/aviso-legal` lee sus datos de `legal-data.ts`. Mientras falten el titular, el NIF o el
domicilio, la página muestra un aviso de configuración pendiente y se publica con
`noindex`: el despliegue debe considerarse bloqueado hasta rellenarlos.

`SITE_BASE_URL` debe ser el origen público **en tiempo de build** para que el canonical y
Open Graph de las páginas prerenderizadas apunten al dominio real. El `Dockerfile` acepta
`ARG SITE_BASE_URL` (por defecto `http://localhost:8088`) y Compose lo pasa como build arg.
En producción hay que sobreescribirlo con el dominio definitivo.

## Caddy

`infra/Caddyfile` añade, antes del catch-all del frontend:

```
handle /sitemap.xml             -> api:8080
handle /robots.txt              -> api:8080
handle /feed.xml                -> api:8080
handle /categorias/*/feed.xml {
    redir * /feed.xml 301
}
```

El orden importa: los `handle` se evalúan de arriba abajo y estas rutas deben quedar antes
del `handle` general del SSR. En `redir`, el primer argumento es el matcher (`*`) y el
segundo el destino; escribir `redir /feed.xml 301` haría que Caddy interpretase `/feed.xml`
como matcher.

## Pruebas y verificación

Backend: **11 tests** específicos de M3 (5 de `SitemapServiceTest`, 1 de `FeedServiceTest`,
2 de `SeoControllerTest` y 3 de `SeoIT`):

- `SitemapServiceTest` (5): URLs públicas absolutas (incluidas `/lanzamientos` y
  `/aviso-legal`, sin `/categorias/*`), variante `hero` como imagen, ausencia de `lastmod`
  sin artículos, `lastmod` de `/lanzamientos` desde el último lanzamiento visible
  actualizado y agenda con el `lastmod` de los conciertos próximos.
- `FeedServiceTest` (1): RSS global con contenido completo en CDATA, autor, categoría y
  portada `hero`.
- `SeoControllerTest` (2): ETag/304 del sitemap y reglas de `robots.txt`.
- `SeoIT` (3, integración con PostgreSQL real): sitemap con URLs absolutas, `image:loc`
  `hero`, `/lanzamientos`, sin `/categorias/` y ETag/304; `robots.txt`; feed global con
  HTML completo y `media:content`.

Frontend: los 169 tests unitarios (33 ficheros) cubren las reglas de `SeoService` (canonical
con `?page=N`, `noindex` sin canonical, JSON-LD de artículo, migas e `ItemList`), la
resolución de Noticias sin filtro de categoría, Lanzamientos (utilidades y catálogo de 16
géneros, resolver y página con desplegable de género, columna de tipo, paginación y estados),
el enlace a `/feed.xml` en el pie, la página de previsualización y la aceptación de
invitaciones (ambas con `noindex,follow` y sin canonical), el dashboard, auditoría y
redactores. El build prerenderiza las cuatro rutas estáticas
(`dist/the-blast-beast-web/browser/{sobre,contacto,privacidad,aviso-legal}/index.html`). La
suite E2E (46 tests, 15 de ellos con axe WCAG 2.1 AA) incluye `/admin/invitar/no-existe` y
`/previsualizacion/no-existe` entre las páginas públicas auditadas.

Verificación en Docker a través de Caddy (`http://localhost:8088`):

- `/sitemap.xml`: 200, XML, URLs absolutas, `lastmod`, `image:loc` con la variante `hero`,
  `/lanzamientos` y ninguna URL `/categorias/*`.
- `/robots.txt`: 200, bloquea `/admin` y `/api/`, apunta al sitemap absoluto.
- `/feed.xml`: 200, RSS 2.0 con los artículos publicados de todas las categorías,
  `content:encoded` en CDATA, `dc:creator`, `media:content` y UTF-8 correcto.
- `/categorias/conciertos/feed.xml`: `301` a `/feed.xml` servido por Caddy; la API ya no
  expone feeds por categoría.
- ETag del sitemap: segunda petición con `If-None-Match` devuelve 304.
- `/sobre`, `/contacto`, `/privacidad` y `/aviso-legal`: 200 con canonical absoluto al
  origen público (el aviso legal sale con `noindex` mientras falten los datos del titular).
- `/lanzamientos`: 200, `BreadcrumbList` Inicio → Lanzamientos + `ItemList` de la página,
  tabla completa con la columna «Tipo» y canonical con `genero` y `pagina` (1-based) solo
  cuando están presentes. Con filtro de género, la descripción SEO usa la etiqueta canónica
  del catálogo.
- `/articulos` (Noticias): título «Todas las noticias — The Blast Beast», `BreadcrumbList`
  Inicio → Noticias y canonical `/articulos?page=N` (la página 0 omite `?page`). Con
  `?tag=<slug>` el título pasa a «Noticias sobre «Etiqueta» — The Blast Beast», la
  descripción se adapta y el canonical conserva `tag` y `page`.
- `/agenda`: 200, `ItemList` con los conciertos de la página y `BreadcrumbList`; canonical
  en la agenda sin filtros y `noindex` sin canonical cuando hay filtros. No hay ficha de
  detalle: los enlaces del listado apuntan a `/agenda#slug`.
- Redirects heredados: `/categorias/lanzamientos` → `/lanzamientos` (convierte `page` en
  `pagina`), cualquier otra `/categorias/:slug` → `/articulos` y `/radar` →
  `/lanzamientos`.
- Portada: enlace RSS y JSON-LD `WebSite`/`SearchAction`.
- Artículo: `NewsArticle`, `BreadcrumbList` Inicio → Noticias → titular, canonical y
  `og:image` con la variante `hero`.
- Artículo inexistente: 404 real con `noindex`.
- `/previsualizacion/:token`: `noindex,follow` sin canonical y aviso visible de que es una
  previsualización privada; `GET /api/v1/preview/{token}` responde `Cache-Control: no-store`
  y `X-Robots-Tag: noindex, nofollow`; un token inválido muestra «Enlace no disponible» con
  `noindex,follow` y sin filtrar datos del artículo.
- `/admin/invitar/:token`: `noindex,follow` sin canonical, fuera del sitemap, del feed y del
  índice.

## Límites conocidos

- Un único sitemap. El límite de 50 000 URLs / 50 MB se alcanzará muy lejos con el ritmo
  actual; cuando ocurra, se parte en un índice de sitemaps.
- El `lastmod` de `/agenda` se calcula con hasta 500 conciertos próximos visibles. Si la
  agenda crece por encima, hay que paginar o subir el límite para que los cambios en
  conciertos posteriores también actualicen la fecha.
- El feed devuelve 30 ítems y no pagina; es el comportamiento habitual en RSS.
- El sitemap se regenera en cada petición. Si el tráfico o el catálogo crecen, el siguiente
  paso es cachear el XML en memoria con invalidación al publicar.
- `SITE_BASE_URL` incorrecto en build produce canonical y OG incorrectos en las páginas
  prerenderizadas aunque el resto del sitio funcione.
