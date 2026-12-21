# M2 — Redacción

> Estado: actualizado el 2026-12-21. Este documento describe lo que hay construido, no lo
> que se planea.

## Alcance

La redacción puede entrar en un panel privado y publicar sin tocar SQL: crear y editar
noticias en Markdown, subir la portada propia de cada una, clasificarlas con su categoría
(etiqueta interna y visual, no sección pública), bandas y etiquetas, consultar el historial
de versiones y mover cada pieza entre borrador, publicado y archivado.

El panel tiene dos roles: `ADMIN` (administrador) ve y gestiona todo el panel, incluida la
creación de perfiles de redactor; `EDITOR` (redactor) queda limitado a redactar sus propios
borradores y consultar en solo lectura sus artículos publicados o archivados. Los perfiles
de redactor se crean y gestionan desde `/admin/redactores`.

Fuera de M2: RSS, sitemap, prerender y despliegue en producción.

## Modelo de datos añadido

```
users ──< refresh_tokens
  │
  └──< articles >── media_assets (cover_media_id)
             │
             └──< article_revisions

media_assets ──< media_assets (parent_id: original -> thumb / hero)
```

- `users`: `password_hash`, `role` (`ADMIN | EDITOR`), `status` (`ACTIVE | DISABLED`) y
  timestamps. La gestión de perfiles de redactor no requiere cambios de esquema.
- `refresh_tokens`: solo se guarda el hash SHA-256; `family_id` permite revocar toda la
  cadena cuando se detecta reutilización.
- `media_assets`: almacena únicamente portadas de artículos. El original y sus variantes
  comparten tabla; las variantes apuntan al original con `parent_id`. No hay biblioteca
  compartida ni endpoint que liste medios.
- `article_revisions`: copia inmutable del contenido antes de cada actualización.
- `articles.cover_media_id`: portada obligatoria para publicar. Al reemplazarla o quitarla
  se borran el original y sus variantes; al eliminar el artículo se limpia también su
  portada si ya no está referenciada.

## Autenticación

| Método | Ruta | Descripción |
|---|---|---|
| POST | `/api/v1/auth/login` | Email + contraseña; devuelve access token y fija la cookie de refresco |
| POST | `/api/v1/auth/refresh` | Rota el refresco y devuelve un access token nuevo |
| POST | `/api/v1/auth/logout` | Revoca el refresco y borra la cookie |
| GET | `/api/v1/auth/me` | Usuario autenticado |
| POST | `/api/v1/auth/password` | Cambia la contraseña y revoca las sesiones abiertas |

Diseño:

- **Access token JWT HS256** de 15 minutos, guardado solo en memoria del navegador
  (`Authorization: Bearer`). Nunca en `localStorage`.
- **Refresh token opaco** de 48 bytes aleatorios en cookie `bb_refresh`: `HttpOnly`,
  `SameSite=Lax`, `Path=/api/v1/auth`, `Secure` configurable y `Max-Age` de 30 días.
- En cada refresco se revoca el token usado y se emite otro. Si llega un token ya revocado,
  se revoca **toda la familia** (`family_id`) y se responde `401 REFRESH_TOKEN_INVALID`.
- El backend es stateless: `SessionCreationPolicy.STATELESS`, sin formulario ni Basic.
- Contraseñas con BCrypt.
- El login limita los fallos por IP y por IP + email (`AUTH_LOGIN_*`). Al superar el
  límite responde `429` con `Retry-After`.
- Cambiar la contraseña exige la actual, aplica una longitud mínima de 12 caracteres y
  revoca todos los refrescos del usuario. La sesión en memoria del navegador se limpia y
  se vuelve al login.
- `JwtAuthenticationFilter` no confía ciegamente en el JWT: en cada petición relee el
  usuario por su id, exige `User::isActive` y construye el `UserPrincipal` con el rol actual
  de la base de datos. Si el perfil se desactiva o elimina, su access token deja de valer al
  instante (`401 AUTH-004`); un cambio de rol surte efecto en la siguiente petición.

### Bootstrap del primer usuario

Si la tabla `users` está vacía y existen `ADMIN_EMAIL` + `ADMIN_PASSWORD`, la API crea un
ADMIN al arrancar. En `dev`/`local` el seed ya crea:

```
redaccion@theblastbeast.com / Redaccion2026!
```

Son credenciales de desarrollo: cámbialas o usa bootstrap en producción.

### Cambio y restablecimiento de contraseña

- En el panel, `/admin/cuenta` permite cambiar la contraseña con la actual. Al guardar se
  revocan los refrescos y se cierra la sesión.
- Si el administrador no puede entrar, el script `ops/reset-admin-password.sh` del repo de
  despliegue pide la nueva contraseña por consola y arranca la API con el perfil
  `reset-password`. No envía correo ni abre el puerto HTTP.
- El perfil `reset-password` se ejecuta como tarea de mantenimiento y termina con código 0
  si el cambio fue correcto. No se activa sobre la API en marcha: es un proceso aparte que
  se conecta a la misma base de datos.

## Perfiles y roles

| Rol | Qué puede hacer |
|---|---|
| `ADMIN` | Ve y gestiona todo el panel: artículos de cualquier autor (crear, editar, publicar, despublicar, archivar, eliminar, portada, revisiones y difusión social), perfiles de redacción, taxonomías, radar, agenda y contactos |
| `EDITOR` | Crea y edita sus propios borradores (contenido, clasificación, portada, revisiones y previsualización de Markdown) y consulta en solo lectura sus artículos publicados o archivados. No ve artículos de otros, no publica, despublica, archiva, elimina ni genera difusión social, y no accede a perfiles, taxonomías (salvo el catálogo de categorías), radar, agenda ni contactos |

### Gestión de perfiles

Todos los endpoints exigen `Authorization: Bearer` y rol `ADMIN`; un `EDITOR` recibe `403`.
La protección por rol está en `SecurityConfig` (`/api/v1/admin/users/**` exige `ADMIN`),
mientras que `AdminUserService` asume que quien llama es administrador.

| Método | Ruta | Descripción |
|---|---|---|
| GET | `/api/v1/admin/users` | Listado paginado (`page`, `size` máx. 50, por defecto 20; `q` sobre nombre o correo; `role`; `status`), ordenado por nombre |
| POST | `/api/v1/admin/users` | Crea un perfil `EDITOR` `ACTIVE`; el correo se normaliza a minúsculas |
| PUT | `/api/v1/admin/users/{id}` | Actualiza nombre, correo y estado (`ACTIVE`/`DISABLED`); el rol no se cambia por API |
| POST | `/api/v1/admin/users/{id}/password` | Restablece la contraseña (12–200 caracteres) y revoca los refresh tokens del perfil |
| DELETE | `/api/v1/admin/users/{id}` | Elimina un perfil sin contenido asociado |

Reglas y errores:

- El alta valida nombre (2–120), correo único sin distinguir mayúsculas y contraseña
  (12–200, `VALIDATION_ERROR`).
- Desactivar un perfil revoca todos sus refresh tokens; además su access token deja de
  valer en la siguiente petición porque `JwtAuthenticationFilter` exige `ACTIVE`.
- Un administrador no puede desactivar ni eliminar su propio perfil (`USER-003`).
- Los perfiles `ADMIN` no se pueden eliminar (`USER-004`).
- Un perfil con artículos como autor o revisiones como editor no se puede eliminar
  (`USER-005`): el administrador debe borrar antes esos artículos.
- No se puede desactivar al último administrador activo (`USER-006`).
- Perfil inexistente: `USER-001`; correo duplicado: `USER-002`.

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
| POST | `/api/v1/admin/articles/{id}/publish` | ADMIN | Publicar |
| POST | `/api/v1/admin/articles/{id}/unpublish` | ADMIN | Volver a borrador |
| POST | `/api/v1/admin/articles/{id}/archive` | ADMIN | Archivar |
| POST | `/api/v1/admin/articles/{id}/social-summary` | ADMIN | Generar textos editables para redes |
| GET | `/api/v1/admin/articles/{id}/revisions` | ADMIN / EDITOR | Historial de versiones (el `EDITOR`, solo de sus artículos) |
| POST | `/api/v1/admin/articles/{id}/revisions/{revisionId}/restore` | ADMIN / EDITOR | Restaurar versión (el `EDITOR`, solo en sus borradores) |
| PUT/PATCH/DELETE | `/api/v1/admin/articles/{id}/cover` | ADMIN / EDITOR | Subir o reemplazar la portada (multipart, máx. 10 MB), editar alt y crédito o quitarla; el `EDITOR`, solo en sus borradores |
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
| CRUD | `/api/v1/admin/users…` | ADMIN | Perfiles de redacción (ver arriba) |

Reglas:

- El `slug` es opcional; si no se envía se genera desde el título y se deduplica.
- En `/api/v1/admin/articles/**`, un `EDITOR` solo puede listar y consultar sus propios
  artículos y editar los que sigan en borrador (incluida la portada, las revisiones y la
  restauración). Cualquier intento sobre un artículo ajeno o sobre uno publicado o
  archivado responde `403 AUTH-003`; publicar, despublicar, archivar, eliminar y generar
  difusión social también responden `403`. El `ADMIN` no tiene esas restricciones.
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

Rutas bajo `/admin`, renderizadas en cliente (`RenderMode.Client`):

| Ruta | Contenido |
|---|---|
| `/admin/login` | Acceso con email y contraseña |
| `/admin/articulos` | Listado con filtros por estado y texto; el administrador ve todos y tiene acciones de estado y borrado; el redactor ve «Mis artículos» sin acciones editoriales («Editar» en borradores y «Ver» en publicados/archivados) |
| `/admin/articulos/nuevo` | Editor de artículo nuevo (el redactor crea borradores) |
| `/admin/articulos/:id` | Editor con vista previa, autoguardado, clasificación e historial; el redactor solo edita sus borradores y el resto lo ve en solo lectura |
| `/admin/radar` | CRUD editorial del radar de lanzamientos (se publica en `/lanzamientos`); solo `ADMIN` |
| `/admin/agenda` | Sincronización con Ticketmaster, historial y curación de conciertos; solo `ADMIN` |
| `/admin/contactos` | Contactos de prensa con búsqueda, filtro por categoría y descarga CSV/Excel; solo `ADMIN` |
| `/admin/redactores` | Gestión de perfiles de redactor: listado con búsqueda, filtros de rol (por defecto `EDITOR`) y estado, alta, edición, restablecimiento de contraseña, activar/desactivar y borrado; solo `ADMIN` |
| `/admin/cuenta` | Cambio de contraseña del usuario autenticado |

Detalles:

- `AuthService` mantiene el access token en memoria y restaura la sesión con la cookie al
  cargar. `authInterceptor` reintenta una vez tras refrescar y redirige al login si falla.
- `adminGuard` protege el layout; las rutas públicas siguen siendo SSR. `adminOnlyGuard`
  protege `radar`, `agenda`, `contactos` y `redactores` y redirige a `/admin/articulos` si
  el usuario no es `ADMIN`. La navegación del redactor muestra solo «Mis artículos»,
  «Cuenta» y «Ver el portal», y la etiqueta del rol se muestra en español
  («Administrador» / «Redactor»).
- En el editor, un redactor ve el formulario en solo lectura cuando el artículo ya no es un
  borrador (`isReadOnly`): se deshabilita el formulario, se ocultan Publicar, Archivar,
  Despublicar, el panel de difusión en redes, «Zona peligrosa», el botón «Redes» y
  «Restaurar», y las acciones de portada quedan deshabilitadas u ocultas. Sus borradores
  nuevos o existentes muestran un aviso de que los cambios se guardan como borrador.
- El editor previsualiza Markdown con debounce de 500 ms y autoguarda a los 2,5 s de
  inactividad si el formulario es válido (nunca en solo lectura).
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

## Pruebas

- Backend: 93 tests unitarios y 85 de integración con Testcontainers. Los perfiles y roles
  añaden `AdminUserIT` (6 casos: alta, filtro y actualización; validaciones de alta;
  desactivación con invalidación inmediata de access token y login; restablecimiento de
  contraseña con revocación de sesiones; guardas de borrado y desactivación; `403` de un
  redactor en gestión de perfiles y resto del panel) y `EditorRoleIT` (4 casos: listado y
  detalle solo de artículos propios; edición de borrador propio con portada, revisiones y
  previsualización; `403` al publicar, despublicar, archivar, eliminar o difundir; el
  administrador ve y gestiona los artículos de cualquier redactor). La portada mantiene
  `AdminArticleCoverIT` (8 casos) y `AdminArticleIT` cubre la creación manual de bandas y
  etiquetas y el enlace a la página de banda.
- Frontend: 91 tests unitarios (24 ficheros; incluye páginas públicas, Lanzamientos con su
  desplegable de género, redacción, contactos de prensa, agenda editorial, el campo de chips
  `NameListInput`, `adminOnlyGuard`, la página de redactores y el listado de artículos por
  rol).
- Verificación manual en navegador: login, restauración de sesión, guard, CRUD de
  artículos y clasificación manual, subida y reemplazo de portada con variantes, borrado
  conjunto, revisiones, 404/410 públicos, logout y flujo de roles (alta de redactor,
  borradores propios, solo lectura y bloqueo de acciones administrativas).

Cubierto en M4: Testcontainers, e2e Playwright y auditoría a11y. Ver
[`05-calidad.md`](./05-calidad.md).

## Docker

- La imagen de la API usa `eclipse-temurin:21-jre-jammy` (glibc) porque `webp-imageio`
  necesita libc nativa. Con Alpine las variantes caerían a PNG.
- El volumen `media` persiste `/app/data/media`.
- Caddy enruta `/media/*` a la API además de `/api/*` y `/actuator/*`.
- Variables nuevas en Compose: `JWT_SECRET`, `AUTH_COOKIE_SECURE`, `AUTH_COOKIE_DOMAIN`,
  `STORAGE_PUBLIC_BASE_URL`, `ADMIN_EMAIL`, `ADMIN_PASSWORD`, `ADMIN_DISPLAY_NAME`.
- `JWT_SECRET` es obligatorio en producción (mínimo 32 bytes). Los perfiles `dev`/`local`
  y el Compose por defecto usan una clave de desarrollo; nunca reutilices esa clave fuera
  de tu máquina.
