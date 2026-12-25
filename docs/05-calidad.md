# M4 — Calidad: integración real, e2e, accesibilidad y rendimiento

> Estado: actualizado el 2026-12-25; tests unitarios y de integración verificados tras
> añadir la autenticación en dos pasos (TOTP estándar compatible con Ente Auth), cerrar la
> sección 6 (invitaciones por email, flujo borrador → revisión → publicado, publicación
> programada, enlace de previsualización, auditoría y resumen editorial), completar el correo
> saliente (HTML + texto con identidad de marca, remitente con nombre, timeouts SMTP, envío
> tras el commit y Mailpit local) y mantener la portada sin artículos repetidos y sus bloques
> de próximos lanzamientos y conciertos, la limpieza de datos de los e2e en `finally`
> (también si un test falla), el responsive de Lanzamientos, la cinta de «Última hora», la
> navegación, el proyecto móvil de Playwright y la prioridad 4 (tiempo de lectura, etiquetas
> clicables y compartir en el detalle). Se mantienen los perfiles con rol (`ADMIN`/`EDITOR`),
> la gestión de redactores por invitación y los límites de redacción por rol, además del
> esqueleto de carga y Lanzamientos acotado a los vigentes. Los 46 e2e existentes no se han
> ampliado con flujos 2FA ni se han reejecutado para este cambio; la última pasada local de
> Lighthouse (2026-12-23) superó todos los umbrales y las cifras detalladas son de esa
> ejecución. Este documento describe lo que hay construido, no lo que se planea.

## Alcance

M4 convierte el proyecto en algo que se puede defender delante de alguien: los tests de
integración corren contra PostgreSQL real, el flujo editorial completo se prueba en un
navegador, la accesibilidad se mide con axe y el rendimiento con Lighthouse. Todo entra
en CI, así que una regresión rompe el build.

| Pieza | Herramienta | Criterio |
|---|---|---|
| Integración backend | Testcontainers + Failsafe | PostgreSQL 17 real, 103 tests |
| Cobertura | JaCoCo | Líneas de `com.theblastbeast.service` ≥ 70 % |
| E2E | Playwright | 46 tests sobre el stack completo (42 escritorio + 4 móvil) |
| Accesibilidad | `@axe-core/playwright` | WCAG 2.1 AA, 0 violaciones |
| Rendimiento y SEO | Lighthouse CI | Móvil: 90 / 95 / 90 / 95 |

Fuera de M4: tests de carga, pruebas en Safari/Firefox (solo Chromium), `visual
regression` y monitorización de producción. Eso pertenece a M5.

## Backend: integración con Testcontainers

`AbstractIntegrationTest` es la base de todos los `*IT`:

- **Un contenedor por JVM.** `PostgreSQLContainer<>(postgres:17-alpine)` se arranca en un
  bloque `static` y se reutiliza entre clases; el coste de Docker se paga una vez.
- **Sin sustituto.** No se usa H2 ni un esquema paralelo: Flyway aplica las mismas
  migraciones que en producción y las consultas nativas (`search_vector`, `pg_trgm`)
  se ejecutan de verdad.
- **Aislamiento.** `@BeforeEach` hace `truncate ... restart identity cascade` de todas las
  tablas, así que cada test parte de cero sin recrear el esquema.
- **HTTP real.** `@SpringBootTest(webEnvironment = RANDOM_PORT)` + `TestRestTemplate`:
  se prueban filtros de seguridad, serialización, códigos de estado, cabeceras y
  negociación de contenido, no solo el servicio.
- **Utilidades de siembra.** `seedUser`, `seedCategory`, `seedBand`, `seedTag`,
  `seedArticle`, `loginAsAdmin` y `refreshCookie` evitan repetir *setup* en cada test.

Distribución de los 103 tests de integración:

| Clase | Tests | Qué cubre |
|---|---|---|
| `AuthIT` | 13 | Login, rotación de refresco, reuso, logout, cambio de contraseña y bloqueo por intentos |
| `PublicApiIT` | 11 | Listado, destacados, detalle, categorías, bandas, búsqueda, 404/410 |
| `AdminArticleIT` | 12 | CRUD, estados, revisiones, publicación, borrado y clasificación manual con enlace a la página de banda |
| `ConcertIT` | 11 | Agenda pública, detalle, filtros, contrato sin precios y administración de la agenda |
| `AdminTaxonomyIT` | 6 | Categorías, bandas y etiquetas |
| `AdminArticleCoverIT` | 8 | Subida multipart, variantes WebP, reemplazo, metadatos, borrado conjunto y publicación con portada |
| `AdminUserIT` | 6 | Invitaciones y perfiles de redacción: crear y listar invitaciones pendientes, entrega manual sin SMTP, revocación, aceptación con creación de perfil `EDITOR` y sesión, validaciones y errores (`INV-*`), `403` de un redactor en gestión de perfiles; perfiles: filtro, actualización, desactivación con invalidación inmediata del access token y del login, restablecimiento de contraseña con revocación de sesiones y guardas de borrado/desactivación |
| `InvitationEmailIT` | 2 | Correo de invitaciones con `JavaMailSender` simulado: entrega `email` sin `invitationUrl`, asunto, remitente con nombre, HTML + texto, enlace del mensaje válido para consultar la invitación; fallo SMTP → `delivery: manual` con enlace, invitación pendiente listada y creación sin errores |
| `TwoFactorIT` | 10 | 2FA TOTP extremo a extremo: alta con QR y clave manual y activación con códigos de recuperación; validaciones de setup/enable; login en dos pasos con TOTP; código de recuperación de un solo uso; bucket de rate limit `2fa:<email>` independiente del paso 1; validaciones del login 2FA (`AUTH-010`/`AUTH-011`); desactivación; regeneración de códigos y desactivación con recuperación; reset de 2FA por administrador; limpieza de 2FA con el reset de emergencia de contraseña |
| `EditorRoleIT` | 4 | Rol `EDITOR`: listado y detalle solo de artículos propios; edición de borrador propio con portada, revisiones y previsualización; `403` al publicar, despublicar, archivar, eliminar o difundir; el administrador ve y gestiona artículos de cualquier redactor |
| `EditorialWorkflowIT` | 2 | Flujo borrador → revisión → publicado: envío a revisión con requisitos y estado inválido, solo lectura del redactor en revisión, devolución a borrador y limpieza de programación; programación, cancelación y publicación automática de vencidos (`article.publish_scheduled` como «Sistema») |
| `PreviewAndAuditIT` | 2 | Enlace de previsualización: crear, regenerar, revocar y `PREV-001`; acceso público en cualquier estado con `Cache-Control: no-store` y `X-Robots-Tag: noindex, nofollow`; auditoría de acciones y `GET /api/v1/admin/audit` solo para `ADMIN` |
| `DashboardIT` | 2 | Resumen editorial: contadores, listas de hasta 5 ordenadas, portada y texto alternativo ausentes y lanzamientos próximos; alcance limitado del redactor a sus artículos con lanzamientos globales |
| `AdminPressContactsIT` | 1 | CSV de contactos autenticado y 401 sin sesión |
| `ReleaseIT` | 5 | Lanzamientos: listado público desde hoy (Europe/Madrid) con facetas canónicas, totales y paginación solo sobre vigentes; exclusión de pasados/ocultos en listado, facetas y calendario ICS; filtro por slug/etiqueta y alias heredados; CRUD editorial con histórico y validaciones (incluido género inválido `GEN-001`) |
| `CorsIT` | 4 | Preflight y peticiones reales desde el origen del sitio y desde uno ajeno |
| `SeoIT` | 3 | Sitemap (con `/lanzamientos` y sin `/categorias/*`), robots y feed global con HTML completo y ETag |
| `ConcertImportIT` | 1 | Importación de eventos de Ticketmaster |

Los unitarios (140, Surefire, en 26 suites) siguen cubriendo la lógica pura de servicios
(incluidos `ReleaseGenreTest` con el catálogo de 16 géneros, alias y validación,
`InvitationMailerTest` con 7 casos de correo y los unitarios de 2FA: `TotpGeneratorTest`,
`TwoFactorCryptoTest`, `TwoFactorServiceTest`, `QrCodeGeneratorTest` y las ampliaciones de
`JwtServiceTest`, `LoginRateLimiterTest`, `AuthenticationServiceTest` y
`PasswordResetServiceTest`), mappers, controladores y propiedades con Mockito. `mvn clean
verify` encadena ambas fases: Surefire en `test`, Failsafe en `verify`.

## Cobertura

JaCoCo se ejecuta en `verify` y aplica una regla explícita:

```xml
<limit>
  <counter>LINE</counter>
  <value>COVEREDRATIO</value>
  <minimum>0.70</minimum>
</limit>
```

Solo sobre el paquete `com.theblastbeast.service`: es donde vive la lógica de negocio y
donde una regla global se diluiría entre mappers y VOs generados.

| Métrica (servicios) | Valor |
|---|---|
| Líneas | **2352 / 2488 = 94,5 %** |
| Ramas | 621 / 825 = 75,3 % |

El paquete `com.theblastbeast.service.social` se mide aparte: 150 / 169 líneas (88,8 %) y
56 / 102 ramas (54,9 %).

El informe HTML queda en `target/site/jacoco/index.html` y CI publica el `.exec`, el XML y
los reportes de Surefire/Failsafe como artefactos.

## Correo de invitaciones

- `InvitationMailerTest` (7 casos unitarios) comprueba sin SMTP, sin `JavaMailSender`,
  estructura `multipart/alternative` (texto plano y HTML), escape de nombre y URL, remitente
  con nombre personalizado y por defecto, saludo genérico, caducidad en `Europe/Madrid`
  (invierno y verano) y fallo SMTP.
- `InvitationEmailIT` (2 casos de integración) usa `@MockitoBean JavaMailSender` y
  `@TestPropertySource` para probar el cableado HTTP completo: entrega `email`, token del
  correo válido en `/api/v1/auth/invitations/{token}`, y fallback `manual` con la invitación
  pendiente cuando el SMTP lanza error.
- El envío real de extremo a extremo se validó en local con **Mailpit**
  (`http://localhost:8025`): invitación creada por API, correo capturado con remitente
  `The Blast Beast <no-reply@theblastbeast.com>`, `multipart/alternative` UTF-8, enlace
  aceptado como `EDITOR` y datos de prueba limpiados. El envío real en producción queda
  pendiente de proveedor SMTP, dominio verificado y credenciales.

## Autenticación en dos pasos (2FA)

- **Unitarios**: `TotpGeneratorTest` (7 casos: vectores RFC 6238, ida y vuelta de Base32,
  Base32 inválido, generación de secretos, ventana de tolerancia de ±1 paso, formato
  incorrecto y paso actual), `TwoFactorCryptoTest` (4 casos: cifrado y descifrado
  AES-256-GCM, rechazo de manipulación, hash HMAC-SHA256 de recuperación y normalización de
  códigos), `TwoFactorServiceTest` (15 casos), `QrCodeGeneratorTest` (1 caso) y las
  ampliaciones de `JwtServiceTest` (4 casos: access token, reto 2FA, un access token no
  sirve como reto y tokens inválidos), `LoginRateLimiterTest` (9 casos con el bucket
  `2fa:<email>`), `AuthenticationServiceTest` (15 casos con login en dos pasos y reto) y
  `PasswordResetServiceTest` (4 casos con la limpieza de 2FA en el restablecimiento).
- **Integración**: `TwoFactorIT` (10 casos) prueba el flujo completo por HTTP con PostgreSQL
  real y Testcontainers: alta con QR y clave manual, validaciones, login en dos pasos con
  TOTP, código de recuperación de un solo uso, rate limit `2fa:<email>`, validaciones del
  login 2FA, desactivación, regeneración de códigos y desactivación con recuperación, reset
  por administrador y limpieza de 2FA con el reset de emergencia de contraseña. Usa el perfil
  `test` con `login-max-attempts: 3`; como el TOTP depende de ventanas de 30 s, el alta
  consume el paso actual y el login TOTP usa el paso siguiente.
- **Frontend**: `npm test` (CI=true) queda en 34 ficheros y 200 tests. `login-page.spec.ts`
  cubre login sin 2FA con `returnUrl`, reto 2FA, código incorrecto con reintento, `AUTH-010`
  con vuelta al paso 1, «← Usar otra cuenta», credenciales incorrectas, validaciones, aviso
  `passwordChanged` y redirecciones con sesión/refresco; `admin-account-page.spec.ts` cubre
  estados, activación (QR, clave manual, código, códigos), validaciones, errores, copia de
  códigos (éxito, sin clipboard y fallo), regeneración, desactivación y error de carga;
  `admin-users-page.spec.ts` cubre badge, botón de reset solo en terceros, confirmación,
  cancelación y error; `admin-audit-page.spec.ts` cubre las etiquetas 2FA.
- **E2E**: los 46 tests existentes no añaden flujos 2FA ni se han reejecutado para este
  cambio. Usan el admin del seed (que arranca sin 2FA) porque `adminAuthHeaders` espera
  `accessToken` en la respuesta de `/api/v1/auth/login`.

## E2E con Playwright

`the-blast-beast-web` incluye `playwright.config.ts` y la carpeta `e2e/`, que atacan el
stack completo (Caddy → SSR → API → PostgreSQL) en `http://localhost:8088`. `E2E_BASE_URL`
permite apuntar a otro entorno.

Los 46 tests e2e actuales no cubren todavía flujos de 2FA: el login de los tests de
administración usa el admin del seed sin 2FA, porque `adminAuthHeaders` espera `accessToken`
directamente en la respuesta de `/api/v1/auth/login` (con 2FA activado la respuesta trae un
reto y no un access token).

| Spec | Tests | Contenido |
|---|---|---|
| `e2e/public.spec.ts` | 19 | Portada y navegación estática, portada sin artículos repetidos entre titular, secundarios y últimas (máximo seis tarjetas en últimas), bloques de portada con 3 próximos lanzamientos y 3 próximos conciertos, enlaces a `/lanzamientos` y `/agenda` y salto a `/agenda#<slug>`, cinta con pausa/play, hover/focus y `prefers-reduced-motion`, volver arriba, detalle con tiempo de lectura, etiquetas enlazadas, bandas, enlaces sociales, copia del enlace y menú nativo simulado, filtrado de Noticias por etiqueta (título, canonical, chip, «Quitar filtro», estado vacío y paginación con `tag`), Noticias con todos los artículos publicados sin filtro por categoría, esqueleto de carga con una respuesta de API retrasada, redirects heredados (`/categorias/*`, `/radar`), Lanzamientos (desplegable de género con «Todos» y 16 géneros, tabla con columna Tipo sin filtro de formato, paginación, estados e ICS), cabecera con secciones/buscador y tabla de Lanzamientos sin scroll horizontal a 768 y 905 px, búsqueda, agenda, 404 real, 404 con buscador/aleatorio, estáticas, sitemap/robots/feed global y `301` de feeds antiguos |
| `e2e/admin.spec.ts` | 8 | Login obligatorio y redirección a `/admin`; resumen editorial con contadores, invitaciones pendientes y auditoría; ciclo crear→clasificar a mano→publicar→verificar→borrar; CRUD del radar con selector de género y aparición en Lanzamientos; filtros; contactos de prensa; agenda editorial; y flujo completo de rol redactor con invitación: el administrador invita desde `/admin/redactores` y copia el enlace manual, el redactor lo acepta en `/admin/invitar/:token` con su contraseña y entra a `/admin`, crea un borrador con portada, genera enlace de previsualización y comprueba `/previsualizacion/:token`, lo envía a revisión, el administrador programa y cancela la programación, lo devuelve a borrador, lo publica, el redactor lo ve en solo lectura y la API le responde `403` en publicar y secciones de administración; limpieza final por API. Los tests que crean artículo, lanzamiento, invitación o perfil limpian en `finally` por la API de administración aunque fallen antes del borrado por la UI |
| `e2e/a11y.spec.ts` | 15 | axe sobre 14 páginas públicas (incluidas Noticias, Noticias filtradas por etiqueta, Lanzamientos, invitación no válida y previsualización no disponible), login y panel autenticado (incluidas las 7 páginas nuevas de administración) |
| `e2e/mobile.spec.ts` | 4 | Proyecto `mobile-chromium` (Pixel 7, solo Chromium): portada con menú hamburguesa, buscador, bloques de próximos lanzamientos y conciertos apilados sin scroll horizontal, cinta sin recorte y pausa/play; Lanzamientos con tarjetas móviles, filtro, paginación, ids únicos, axe y sin scroll horizontal; Agenda con calendario, filtros y paginación; detalle con lectura, etiquetas, compartir, relacionadas y cinta y salto a Noticias filtradas por etiqueta, sin scroll horizontal |

Detalles que hacen la suite fiable:

- El test editorial crea un artículo con marca de tiempo, escribe banda y etiqueta a mano,
  sube una portada, comprueba que aparece en el portal con su imagen y que el enlace de la
  banda lleva a `/bandas/metallica` con el artículo listado, y **lo borra al final** por la
  UI. Tras el borrado verifica que la portada ya no se sirve.
- La limpieza no depende de que el flujo llegue al final: artículo, lanzamiento y perfil se
  borran en un bloque `finally` mediante la API de administración (el artículo se localiza
  por su `id` o, si aún no se conoce, por su título). Así un fallo intermedio no deja restos
  en la base.
- El test de roles invita a un redactor con marca de tiempo, usa un segundo contexto de
  navegador para aceptar la invitación y operar como redactor, y al final el administrador
  revoca las invitaciones pendientes, elimina el artículo y después el perfil. Como el
  perfil no se puede borrar mientras tenga artículos (`USER-005`), el orden de limpieza
  importa; el `finally` cierra el contexto del redactor, revoca invitaciones pendientes del
  correo de prueba (`revokeTestInvitations`), borra primero el artículo y después el perfil.
- Los tests de accesibilidad recorren las rutas principales y el panel autenticado, no
  solo una página de muestra; el proyecto móvil audita además las tarjetas de Lanzamientos
  con axe.
- Playwright separa la suite de escritorio (`chromium`) del proyecto móvil
  (`mobile-chromium`, dispositivo Pixel 7 con Chromium). El spec móvil se acota a portada,
  Lanzamientos, Agenda y detalle para no duplicar toda la suite; CI solo instala Chromium.
- En CI, `retries: 1` y `workers: 2`; en local también 2 workers, porque axe y el SSR son intensivos en CPU.
- Playwright genera `playwright-report/` y guarda traza, captura y vídeo solo cuando algo
  falla. Ambos directorios están en `.gitignore`.
- `npm run e2e` y `npm run lighthouse` se ejecutan contra el mismo stack levantado con
  `docker-compose.e2e.yml`; el job de CI lo destruye con `down -v` al terminar.
- El e2e de contactos monta el fixture `src/test/resources/press/` de la API en `/app/docs`.
  El CSV real vive en el repo privado de despliegue y no se usa en CI, así que la suite no
  depende de datos de contacto reales.

## Accesibilidad

`@axe-core/playwright` analiza con los tags `wcag2a`, `wcag2aa`, `wcag21a` y `wcag21aa`.
Criterio: **cero violaciones** en cada página escaneada.

Lo que se corrigió al medir:

- Contraste insuficiente en metadatos del listado editorial (`text-muted/60` → `text-muted`).
- El antiguo `<select>` de portada basado en biblioteca se sustituyó por un
  `<input type="file">` etiquetado («Imagen de portada»), con alt, crédito y estados
  anunciados con `role="status"`/`role="alert"`.
- El editor ya no expone la ruta retirada `/admin/medios`.

También se mantienen el enlace "Saltar al contenido", los landmarks (`header`, `nav`,
`main`, `footer`), el foco visible y los `aria-label` de la navegación. La cinta «Última
hora» añade un botón visible de pausa/play (WCAG 2.2.2) con etiqueta accesible dinámica,
mantiene la pausa en hover y foco dentro de la cinta y oculta animación y control con
`prefers-reduced-motion`.

## Rendimiento con Lighthouse

`lighthouserc.cjs` mide en móvil (`formFactor: mobile`, 412×823, DPR 1.75) con throttling
simulado, sobre cuatro URLs: portada, Noticias (`/articulos`), detalle y `/sobre`.

| Categoría | Umbral |
|---|---|
| Performance | 0,90 |
| Accesibilidad | 0,95 |
| Buenas prácticas | 0,90 |
| SEO | 0,95 |

**Cinco pasadas por URL y mediana.** Lighthouse tiene una varianza enorme entre
ejecuciones (arranque en frío de SSR, JIT de la API, cachés vacías): la misma portada
puede dar 0,73 y 0,97 seguidas. Con `numberOfRuns: 5` y `aggregationMethod: 'median'` el
resultado no lo decide un pico puntual, pero una regresión real sigue suspendiendo.

Mediana de la última ejecución local completa (2026-12-23, tras la sección 6 y el arreglo
del CLS del CSS crítico; CLS 0,0000 en las 20 pasadas):

| URL | Performance | A11y | Buenas prácticas | SEO |
|---|---|---|---|---|
| `/` | 0,95 | 1,00 | 1,00 | 1,00 |
| `/articulos` | 0,98 | 1,00 | 1,00 | 1,00 |
| `/articulos/metallica-anuncia-gira-europea-2027` | 0,93 | 1,00 | 1,00 | 1,00 |
| `/sobre` | 1,00 | 1,00 | 1,00 | 1,00 |

La pasada local del 2026-12-23 superó todas las aserciones y la workflow Web reejecuta
Lighthouse CI sobre el stack limpio tras cada cambio.

### Lo que costó llegar ahí

Tres problemas reales, no cosméticos:

**1. El transfer cache no se reutilizaba.** El SSR llamaba a la API por
`http://api:8080` y el navegador por rutas relativas, así que las claves de
`TransferState` no coincidían y la hidratación repetía todas las peticiones. Ahora:

- En navegador, `API_BASE_URL` resuelve a `location.origin` (sigue siendo same-origin).
- `HTTP_TRANSFER_CACHE_ORIGIN_MAP` mapea el origen interno de la API al origen público
  del sitio, pero solo se provee en el servidor.

Resultado: la portada se hidrata con **cero peticiones `/api`**.

**2. La API impedía el transfer cache.** Spring Security enviaba `no-store` por defecto,
y Angular excluye del transfer cache las respuestas con `Cache-Control` no cacheable.
`CacheControlFilter` decide ahora la política:

| Ruta | Cabecera |
|---|---|
| `GET /api/v1/**` público (artículos, categorías, búsqueda, ping) | `public, max-age=60, stale-while-revalidate=30` |
| `/api/v1/auth/**` (incluida la consulta pública de invitación) y `/api/v1/admin/**` | `no-store` |
| `/api/v1/preview/**` | `no-store` y `X-Robots-Tag: noindex, nofollow` |
| `/sitemap.xml`, `/robots.txt`, `/feed.xml` | Las suyas propias, de M3 |

El filtro corre con `Ordered.HIGHEST_PRECEDENCE + 10` para escribir antes de que Spring
Security fije sus cabeceras, y `SecurityConfig` desactiva su `cacheControl` por defecto.

**3. La navegación ya no depende de la API.** El antiguo `CategoryStore` esperaba a que
cargaran las categorías para pintar el menú y podía bloquear la hidratación de páginas
prerenderizadas como `/sobre`. Al simplificar la arquitectura se eliminó: el header se
renderiza con la navegación estática (Inicio · Noticias · Lanzamientos · Agenda), el build
no consulta la API y ningún inicializador bloquea la hidratación.

**4. El CSS crítico inline provocaba un CLS de 0,231 en el detalle.** En CI, tres de cada
cinco pasadas del detalle bajaban a 0,82–0,83 por un desplazamiento de 4 px de la sección del
artículo. La causa era Beasties (el inliner de Angular 22.2.6, también en 0.5.7): su
serializador escribe `;` tras cada regla `@property` (`};@property`), el navegador solo
registra la primera y `--tw-border-style` de Tailwind 4 queda sin definir, así que los
bordes `border-b`/`border` medían 0 px con el CSS crítico y 1 px al aplicarse la hoja
completa asíncrona. `angular.json` fija `optimization.styles.inlineCritical: false` en
producción (manteniendo la minificación): la hoja completa se sirve como stylesheet normal y
render-blocking, desaparece la discrepancia entre árboles de estilos y el CLS queda en 0 en
las 20 pasadas. Tampoco se emite el loader inline de Beasties, por lo que la CSP de Caddy ya
no necesita su hash.

### Nota sobre Chrome en Windows

En local, Chrome completo añade una tarea de *rasterización* de imagen no atribuible de
1,5–2 s que hunde el TBT. Los números de arriba se midieron con el *headless shell* de
Playwright (`chromium_headless_shell-*`) apuntando `CHROME_PATH` a él. En CI Ubuntu se
usa `/usr/bin/google-chrome` y no hace falta este ajuste: la misma aplicación puntúa
igual.

## Cómo ejecutarlo

```bash
# Backend: unitarios + integración + cobertura
./mvnw verify

# Frontend: unitarios
npm test -- --watch=false

# Stack completo para e2e y Lighthouse
docker compose -f docker-compose.e2e.yml up -d --build
E2E_BASE_URL=http://localhost:8088 npm run e2e
E2E_BASE_URL=http://localhost:8088 npm run lighthouse
```

En Windows, con PowerShell, hay que usar `npm.cmd` y añadir al `PATH` del workspace
`.toolchain\node` y `.toolchain\git\cmd`.

## CI

- **API**: `mvn clean verify` con Docker disponible en `ubuntu-latest`; publica reportes
  de surefire, failsafe y JaCoCo.
- **Web**: job `build` (unitarios + build SSR) y job `e2e` que hace checkout de la API
  como repo hermano, levanta `docker-compose.e2e.yml`, espera a `/api/v1/ping` y a `/`,
  ejecuta Playwright y Lighthouse, sube `quality-reports` y baja el stack siempre.

Los informes quedan como artefacto durante 7 días. Si el repo de la API fuese privado,
`API_REPO_TOKEN` debe tener permiso de lectura.
