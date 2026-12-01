# Snippet Service

Microservicio central de Snippet Searcher. Es la **única puerta de la UI**: guarda
snippets, tests y reglas, y orquesta a Language Service (validar, formatear, lintear,
testear) y Permission Service (quién puede qué). La UI no conoce a los otros dos
servicios (D01).

Spring Boot 4 · Java 21 · PostgreSQL · Redis Streams · Flyway · Gradle.

## Cómo correr local

Hace falta una base PostgreSQL y las URLs de los otros dos servicios.

1. Levantar PostgreSQL (ejemplo con Docker):
   ```bash
   docker run --name snippet-db -e POSTGRES_DB=snippets \
     -e POSTGRES_USER=snippets -e POSTGRES_PASSWORD=snippets \
     -p 5432:5432 -d postgres:16-alpine
   ```
2. Correr el servicio:
   ```bash
   ./gradlew bootRun
   ```
   Flyway aplica todas las migraciones de `src/main/resources/db/migration` (hoy `V1`–`V10`) al arrancar. El servicio queda en
   `http://localhost:8080`.

### Build y tests
```bash
./gradlew build
```
Compila, corre los tests (unitarios con Mockito, controllers con `@WebMvcTest`,
repositorios con Testcontainers + PostgreSQL real, clientes con WireMock) y verifica
cobertura ≥ 80 % (JaCoCo). Requiere Docker para los tests de repositorio.

## Variables de entorno

| Variable | Default | Para qué |
|---|---|---|
| `PORT` | `8080` | Puerto HTTP |
| `DB_URL` | `jdbc:postgresql://localhost:5432/snippets` | Datasource |
| `DB_USER` | `snippets` | Usuario de la base |
| `DB_PASSWORD` | `snippets` | Password de la base |
| `LANGUAGE_SERVICE_URL` | `http://localhost:8082` | Base URL de Language Service |
| `PERMISSION_SERVICE_URL` | `http://localhost:8081` | Base URL de Permission Service |
| `ASSETS_SERVICE_URL` | `http://localhost:8083` | Base URL de Assets Service (solo se usa con `SNIPPET_STORAGE=assets`) |
| `SNIPPET_STORAGE` | `database` | Dónde vive el contenido: `database` (columna `content`) o `assets` (Assets Service, D06) |
| `SNIPPET_MIGRATE_ON_STARTUP` | `true` | En modo `assets`, sube al arrancar el contenido que sigue en la columna (idempotente, en segundo plano) |
| `SNIPPET_MIGRATION_BATCH_SIZE` | `100` | Tamaño de página del migrador |
| `REDIS_URL` | `redis://localhost:6379` | Redis (transporte de las tareas asíncronas) |
| `REDIS_STREAM_TASKS` | `tasks:printscript` | Stream donde se publican las tareas de lint/format |
| `REDIS_STREAM_RESULTS` | `tasks:results` | Stream de resultados de los workers |
| `REDIS_RESULTS_GROUP` | `snippet-service` | Consumer group de los resultados |
| `TASK_TIMEOUT` | `5m` | Tiempo antes de que el reaper re-encole un snippet `PENDING` (máx. 3 veces, luego `FAILED`) |
| `TASK_REAPER_INTERVAL` | `60s` | Cada cuánto corre el reaper |
| `REDIS_METRICS_ENABLED` | `true` | Activa `RedisSaturationReporter` (evento custom `RedisSaturation`); `false` lo desactiva |
| `REDIS_METRICS_INTERVAL` | `30s` | Cada cuánto se reporta el evento `RedisSaturation` |
| `REDIS_STREAM_DEAD_LETTER` | `tasks:printscript:dead` | Dead-letter stream de language-worker; su largo se reporta como `deadLetterLength` |
| `TASK_RETRY_BACKOFF` | `2s` | Espera (multiplicada por el nº de fallos) antes de reintentar un resultado que falló al aplicarse |
| `ENGINE_CHECK_INTERVAL` | `10m` | Cada cuánto se consulta `GET /languages` para detectar una `engineVersion` nueva (también al arrancar). Si cambió, o el lenguaje es nuevo, se re-encola el lint de todos sus snippets |
| `TASKS_CONSUMER_ENABLED` | `true` | Apaga el consumidor de resultados (útil en tests o réplicas sin consumidor) |
| `INTERNAL_API_TOKEN` | (vacío) | Secreto compartido (aleatorio, ≥ 32 caracteres) que se manda como `X-Internal-Token` a Permission, Language y Assets. **Obligatorio**: sin él la app no arranca. Nunca se loguea |
| `INTERNAL_AUTH_ENABLED` | `true` | Solo `true` o `false` (otro valor no arranca). `false` (tests, compose local) hace opcional el token y loguea un WARN; si igual está seteado se sigue mandando |
| `SERVICES_CONNECT_TIMEOUT` | `2s` | Timeout de conexión a Language, Permission y Assets |
| `SERVICES_LANGUAGE_READ_TIMEOUT` | `15s` | Timeout de lectura hacia Language. Debe ser ≥ timeout de ejecución de Language (`INGSIS_EXECUTION_TIMEOUT`, 10 s) + 5 s, para recibir su 422 `EXECUTION_TIMEOUT` antes de cortar |
| `SERVICES_PERMISSION_READ_TIMEOUT` | `15s` | Timeout de lectura hacia Permission (la búsqueda de usuarios pasa por Auth0, peor caso ~14 s) |
| `SERVICES_ASSETS_READ_TIMEOUT` | `10s` | Timeout de lectura hacia Assets |
| `SERVICES_CIRCUIT_BREAKER_ENABLED` | `true` | Circuit breakers hacia los servicios (ver Resiliencia). `false` solo para diagnóstico |
| `SERVICES_CIRCUIT_BREAKER_OPEN_WAIT` | `30s` | Cuánto falla rápido (503) un breaker abierto antes de dejar pasar llamadas de prueba |
| `REDIS_TIMEOUT` | `5s` | Timeout por comando de Redis (Lettuce usa 60 s por defecto) |
| `REDIS_CONNECT_TIMEOUT` | `2s` | Timeout de conexión a Redis |
| `RUN_IDLE_TIMEOUT` | `6m` | Inactividad máxima del relay WebSocket de ejecución |
| `DB_INIT_FAIL_TIMEOUT_MS` | `60000` | Hikari `initialization-fail-timeout`: cuánto espera el arranque a que Postgres acepte conexiones antes de abortar (`-1` = espera indefinida, `0` = falla enseguida) |
| `FLYWAY_CONNECT_RETRIES` | `10` | Reintentos de Flyway al conectarse a la base durante el arranque |
| `FLYWAY_CONNECT_RETRIES_INTERVAL` | `3s` | Espera entre reintentos de conexión de Flyway |

Con `SNIPPET_STORAGE=assets` el contenido se guarda en `/v1/assets/{snippetId}` y la columna `content`
queda en `NULL` (Snippets conserva solo la metadata). Las filas viejas se migran al arrancar o, si
no, al leerlas (si Assets responde 404 y la columna tiene texto, se sirve y se sube en el momento).
El formateo asíncrono por cambio de reglas pisa el original (una sola copia, D21); la nota de US 13 queda con
original == formateado después de un formateo. V12 elimina `formatted_content` y `formatted_source_hash`.
Volver a `database` después de migrar requiere devolver el contenido a la columna: no es automático.

Si Assets responde `409 Conflict` a un `POST` (el `snippetId` ya existe: migración concurrente de
otra instancia o un huérfano de un intento anterior), Snippets lo toma como "ya subido" y hace `PUT`
con el contenido que tiene (en la migración la columna `content` es la fuente de verdad) y recién
después limpia la columna. Un 409 ya no cuenta como fallo.

### Resiliencia hacia Language, Permission y Assets

- **Timeouts por cliente**: conexión 2 s para los tres; lectura 15 s Language, 15 s Permission, 10 s
  Assets. El JWKS de Auth0 se baja con 2 s / 5 s.
- **Circuit breaker por servicio** (Resilience4j, un breaker para Language, otro para Permission y otro
  para Assets; el de Language también protege el handshake WebSocket de `/run`). Ventana de las
  últimas **10** llamadas; con al menos **5** llamadas y **≥ 50 %** de fallas se abre. Abierto, responde
  enseguida **503** `SERVICE_UNAVAILABLE` (`"Language Service is temporarily unavailable; try again in
  a few seconds"`) sin tocar la red durante `SERVICES_CIRCUIT_BREAKER_OPEN_WAIT` (30 s); después deja
  pasar **3** llamadas de prueba y, si fallan menos del 50 %, se cierra. Solo cuentan como falla los
  errores de conexión, los timeouts y los 5xx; un 4xx (por ejemplo el 422 `EXECUTION_TIMEOUT` o
  `INVALID_SOURCE` de Language) es un error del pedido y cuenta como éxito. Cada cambio de estado se
  loguea (WARN al abrir) y se registra como evento custom `CircuitBreakerStateChange`
  (`service`, `fromState`, `toState`) en New Relic.
- **Reintentos**: solo `GET` (idempotentes) y solo si la conexión fue rechazada (`ConnectException`:
  no se llegó a mandar nada, típico de una task reiniciando en un rolling update): 1 reintento a los
  200 ms. Los timeouts y los 5xx no se reintentan, porque multiplicarían la espera del usuario y la
  carga sobre un servicio que ya está mal.
- **Timeout de ejecución**: si Language corta el código del usuario responde 422 `EXECUTION_TIMEOUT`;
  Snippets lo devuelve igual, 422 `EXECUTION_TIMEOUT` con el mensaje de Language (`"Tiempo de
  ejecución agotado (10 s)"`).

### Arranque resiliente

Mientras Postgres u otros servicios todavía levantan, el servicio espera en vez de morir: Hikari
espera hasta `DB_INIT_FAIL_TIMEOUT_MS` a la primera conexión y Flyway reintenta
(`FLYWAY_CONNECT_RETRIES` x `FLYWAY_CONNECT_RETRIES_INTERVAL`). Los reintentos están acotados: una
base mal configurada sigue abortando el arranque (con el error real) al agotarse. Lo demás ya no
mata el arranque: el consumidor de Redis reintenta cada ciclo (crea el grupo con `MKSTREAM`), el
`EngineVersionWatcher` registra un warning y reintenta en el siguiente tick, y la migración a
Assets corre en segundo plano.

Las extensiones de archivo para la descarga se configuran en `application.yml`
(`download.extensions`, con `download.fallback`).

## Request id (`X-Request-ID`)

nginx manda `X-Request-ID` en cada request. Snippets lo lee (si falta o no es `[A-Za-z0-9._-]{1,128}`
genera un UUID), lo pone en el MDC como `requestId` (aparece en cada línea de log: `%5p [%X{requestId:-}]`),
lo devuelve en el header de la respuesta y lo reenvía en todas las llamadas salientes a Language,
Permissions y Assets, y en el handshake WebSocket hacia Language (`/run` y `/tests/{id}/run`). No viaja
en las tareas de Redis como campo (nullable) `requestId` del `TaskEvent` publicado en
`tasks:printscript` (null cuando no hay request, p. ej. el reaper).

## Logs de eventos de negocio

Decisión del responsable del proyecto: se loguean en INFO los eventos de negocio (no las lecturas)
con el formato `<evento> clave=valor clave=valor` (evento en minúsculas con puntos), y los ids
también van en el MDC, que el agente de New Relic reenvía como atributos del log. Nunca se loguea
contenido de snippets, tokens, JSON de reglas ni inputs/outputs de tests.

Claves MDC: `requestId`, `userId` (el `sub` de Auth0), `snippetId`, `taskId`, `taskType`. Se limpian
siempre al terminar el request / el mensaje del consumidor / el log del WebSocket.

| Evento | Claves del mensaje | Dónde |
| --- | --- | --- |
| `snippet.created` | snippetId, language, version, sizeBytes | `SnippetService.create` (editor y archivo) |
| `snippet.updated` | snippetId, contentChanged, changedFields | `SnippetService.update` |
| `snippet.deleted` | snippetId | `SnippetService.delete` |
| `snippet.shared` | snippetId, targetUserId, role | `SharingService.share` |
| `rules.updated` | language, kind, queuedTasks | `RuleApplier.saveAndEnqueue` |
| `task.result.applied` | snippetId, taskId, type, status, attempts, latencyMs | `ResultProcessor` |
| `format.applied` | snippetId, taskId, changed, lintRequeued | `ResultProcessor.applyFormat` |
| `test.run.finished` | snippetId, testId, result (PASSED/FAILED) | run sincrónico, WebSocket y resultado asíncrono |
| `run.session.finished` | snippetId, closeCode, durationMs | `RunHandler` y `TestRunHandler` |
| `task.result.stale` (DEBUG) | snippetId, taskId, type | `ResultProcessor` |

(No existe un endpoint para dejar de compartir, así que no hay `snippet.unshared`.)

Ejemplo en New Relic: `SELECT * FROM Log WHERE requestId = '<id>'` (o `WHERE snippetId = '<uuid>'`).

## Autenticación entre servicios (`X-Internal-Token`)

Snippets es el único que llama a Permission, Language y Assets. Cada llamada saliente (HTTP y el
handshake WebSocket hacia Language en `/run` y `/tests/{id}/run`) lleva `X-Internal-Token` con el
valor de `INTERNAL_API_TOKEN`; los receptores lo comparan y responden 401 si no coincide. Si el
token está vacío la app no arranca, salvo `INTERNAL_AUTH_ENABLED=false` (tests/local).

## Health (Actuator)

Solo se expone el endpoint `health`, en el mismo puerto 8080 y sin autenticación (ni JWT ni
`X-User-Id`). No muestra detalles ni componentes: la respuesta es solo `{"status":"UP"}` (o `DOWN`
con HTTP 503).

| Path | Qué chequea |
|---|---|
| `/actuator/health/liveness` | Que el proceso esté vivo (`livenessState`). Es el que usa el healthcheck de Swarm |
| `/actuator/health/readiness` | `readinessState` + PostgreSQL (`db`) + Redis (`redis`). Nunca incluye Language, Permission ni Assets (evita fallas en cascada) |
| `/actuator/health` | Estado agregado |

Como nginx reenvía `/api/*` a este servicio, desde afuera quedan en `/api/actuator/health/**`.
Cualquier otro path bajo `/actuator` (incluido `/actuator` mismo) responde 401/403 aunque alguien
exponga más endpoints por configuración: la cadena de seguridad solo deja pasar `health`.

## Autenticación

Los endpoints requieren un access token de Auth0 (`Authorization: Bearer <jwt>`). Se valida la
firma (JWKS), el issuer, la audience y el vencimiento; el usuario es el `sub` del token. Sin
identidad o con un token inválido, el servicio responde `401 UNAUTHENTICATED` (D02).

| Variable | Default | Descripción |
|---|---|---|
| `AUTH0_ISSUER_URI` | (vacío) | Issuer del tenant, con `/` final: `https://tenant.auth0.com/` |
| `AUTH0_AUDIENCE` | (vacío) | API identifier de Auth0 (la audience del token) |
| `AUTH_HEADER_IDENTITY_ENABLED` | `false` | Si es `true`, una request sin Bearer puede identificarse con `X-User-Id: <userId>`. Solo tests, local y e2e; nunca en prod |
| `AUTH0_JWKS_URI` | derivado del issuer | Opcional, solo para tests |

Hay que configurar `AUTH0_ISSUER_URI` + `AUTH0_AUDIENCE`, `AUTH_HEADER_IDENTITY_ENABLED=true`, o
ambos; si no, la app no arranca. Con el header habilitado y sin `AUTH0_*`, arranca y acepta solo
`X-User-Id`. El decoder no consulta a Auth0 al arrancar. La descarga del JWKS tiene timeouts
(conexión 2 s, lectura 5 s) para que un Auth0 lento no deje requests colgadas.

### Scopes (`read:snippets` / `write:snippets`)

Además de validar el token, cada request necesita un scope:

| Request | Scope |
|---|---|
| `GET`, `HEAD` | `read:snippets` |
| `POST`, `PUT`, `PATCH`, `DELETE` | `write:snippets` |
| Ejecutar código: WebSocket `/snippets/{id}/run`, WebSocket y REST `/snippets/{id}/tests/{testId}/run` | `write:snippets` |

Ejecutar es una acción, no una lectura (consume CPU de Language y el test run guarda `lastStatus`),
así que pide `write:snippets` aunque el handshake del WebSocket sea un `GET`; es el mismo criterio que
el `POST` del test run REST. Los scopes se leen del claim `scope` (separado por espacios) y del claim
`permissions` (array, RBAC de Auth0); vale cualquiera de los dos. `/actuator/health/**` no pide nada.
Las identidades por `X-User-Id` (`AUTH_HEADER_IDENTITY_ENABLED=true`, solo tests/local) no se chequean.

| Variable | Default | Descripción |
|---|---|---|
| `AUTH_SCOPES_MODE` | `report` | `enforce`: si falta el scope responde **403** `FORBIDDEN` (`"Missing required scope: write:snippets"`, header `WWW-Authenticate: Bearer error="insufficient_scope"`). `report`: deja pasar, loguea un WARN por usuario (`sub`) y scope faltante como máximo cada hora, y agrega el atributo `missingScope` a la transacción de New Relic. Otro valor: la app no arranca |

El default es `report` porque el tenant de Auth0 todavía no define estos permisos: con `enforce`
todos los tokens actuales (sin scopes) recibirían 403. Para pasar a `enforce`:

1. **Definir los permisos en la API.** Auth0 Dashboard → *Applications* → *APIs* → la API cuyo
   *Identifier* es `AUTH0_AUDIENCE` → pestaña *Permissions*: agregar `read:snippets` ("Leer snippets,
   reglas y tests") y `write:snippets` ("Crear, editar, borrar, compartir y ejecutar").
2. **Dárselos a los usuarios del SPA (RBAC, sin cambios en la UI).** En la misma API → *Settings* →
   *RBAC Settings*: activar **Enable RBAC** y **Add Permissions in the Access Token** y guardar.
   Después *User Management* → *Roles* → *Create Role* (p. ej. `snippet-user`) → pestaña
   *Permissions* → *Add Permissions* → elegir la API y tildar los dos. Asignar el rol a todos los
   usuarios (*Users* → usuario → *Roles* → *Assign Roles*) y a los nuevos (por ejemplo con una Action
   *Post Login* que asigne el rol vía Management API si el usuario no tiene roles). El access token
   pasa a traer `"permissions": ["read:snippets","write:snippets"]`.
   - Alternativa sin RBAC: dejar RBAC apagado y que el SPA pida los scopes en el login
     (`authorizationParams.scope = "openid profile email read:snippets write:snippets"`, con la
     `audience` de la API); Auth0 los pone en el claim `scope`. Requiere un cambio en printscript-ui.
3. **Clientes M2M (si hay).** En la API → pestaña *Machine to Machine Applications*: autorizar cada
   aplicación y tildar los permisos que necesita. Sus tokens (client credentials) traen `scope`.
4. **Verificar en modo `report`.** Con tokens nuevos (cerrar sesión y volver a entrar), no deben
   aparecer más WARN `lacks scope` en los logs, y en New Relic
   `SELECT count(*) FROM Transaction WHERE missingScope IS NOT NULL FACET missingScope SINCE 1 day ago`
   debe dar 0.
5. **Activar.** Poner `AUTH_SCOPES_MODE=enforce` en el entorno de snippet-service y redeployar. Para
   volver atrás, `AUTH_SCOPES_MODE=report`.

## Endpoints

Todos requieren identidad (ver Autenticación). Errores con el formato común
`{ "error": "CODE", "message": "...", "details": [] }` (D03).

### Snippets
| Método | Path | Descripción |
|---|---|---|
| `POST` | `/snippets` | Crear desde editor (JSON). `name`, `description`, `language` y `version` son obligatorios (no vacíos) |
| `POST` | `/snippets/revalidate` | Re-encola el lint de todos tus snippets (OWNER) con tus reglas. Responde **202** `{queued}`. Útil para demos de la revalidación |
| `POST` | `/snippets/format` | Formatear contenido `{content, language, version}` con tus reglas FORMAT → `{content}`; 422 si es inválido (D21) |
| `POST` | `/snippets/upload` | Crear desde archivo (multipart: `file`, `name`, `description`, `language`, `version`, todos obligatorios) |
| `GET` | `/snippets/{id}` | Ver un snippet (incluye `sharedWith` si sos OWNER, y `lintError`: el mensaje del worker si `lintStatus` es `FAILED`, si no `null`) |
| `GET` | `/snippets` | Listar con `relation`, `name`, `language`, `lintStatus`, `sort`, `order`, `page`, `size` |
| `PUT` | `/snippets/{id}` | Actualizar (editor, parcial); revalida y re-lintea si cambia el contenido. `description`, si viene, no puede ser vacía |
| `PUT` | `/snippets/{id}/upload` | Actualizar (archivo) |
| `DELETE` | `/snippets/{id}` | Borrar (snippet + tests + permisos) |
| `GET` | `/snippets/{id}/download?formatted` | Descargar el contenido actual, o con `formatted=true` formateado al vuelo con las reglas del owner (D15/D21) |

### Ejecución interactiva (WebSocket)
| Protocolo | Path | Descripción |
|---|---|---|
| `WS` | `/snippets/{id}/run?access_token=<JWT>` | Ejecuta el snippet y hace de relay con Language (US10). En prod: `wss://<host>/api/snippets/{id}/run` |

- Autenticación: los browsers no pueden mandar headers en un WebSocket, así que el JWT va en
  `?access_token=` (solo en esta ruta; el resto de la API lo ignora). Con
  `AUTH_HEADER_IDENTITY_ENABLED=true` se acepta `?userId=<id>` (o `X-User-Id`). Sin identidad o con
  un token inválido el handshake responde 401. No se loguea el token.
- Autorización: permiso READ sobre el snippet. Si falla (o el snippet no existe) se cierra con
  **1008** sin abrir sesión con Language.
- Relay hacia `ws://<LANGUAGE_SERVICE_URL>/languages/{language}/run`: el primer mensaje a Language es
  `{type:"start", content, version, env:{}}`. Mensajes JSON sin modificar:
  UI → Language `{type:"input", value}` y `{type:"stop"}`;
  Language → UI `{type:"output", value}`, `{type:"input-request", prompt}`, `{type:"finished"}` y
  `{type:"error", message, line?, column?}`.
- Cierre: el código de Language se reenvía a la UI sin cambios (1000 en `finished`, `stop`, errores
  del programa y timeout de input; 1008 por violación de protocolo; 1011 por error interno, "busy"
  o el límite de 5 min). Snippets usa 1008 si falla la identidad o el permiso y 1011 si Language
  no responde, corta sin código o el relay falla (antes manda un `error`). Cerrar un lado cierra el otro.
- `RUN_IDLE_TIMEOUT` (`run.idle-timeout`, default `6m`): red de seguridad si no pasa ningún mensaje.

### Compartir
| Método | Path | Descripción |
|---|---|---|
| `GET` | `/users?search&limit` | Buscar usuarios (proxy a Permission) |
| `POST` | `/snippets/{id}/share` | Compartir con `{ userId }` como READ |

### Tests
| Método | Path | Descripción |
|---|---|---|
| `POST` | `/snippets/{id}/tests` | Crear un test |
| `GET` | `/snippets/{id}/tests` | Listar tests |
| `PUT` | `/snippets/{id}/tests/{testId}` | Actualizar un test |
| `DELETE` | `/snippets/{id}/tests/{testId}` | Borrar un test |
| `POST` | `/snippets/{id}/tests/{testId}/run` | Correr un test, respuesta única al final (delega el assert en Language) |
| `WS` | `/snippets/{id}/tests/{testId}/run?access_token=<JWT>` | Correr un test transmitiendo la salida en vivo (US 9). En prod: `wss://<host>/api/snippets/{id}/tests/{testId}/run` |

`lastStatus` de un test (`GET /snippets/{id}/tests`): `NOT_RUN`, `PENDING`, `PASSED` o `FAILED`.
`lastError` (string o `null`): con `FAILED`, el motivo cuando se conoce (el `errorMessage` del worker
o el error de Language en el run REST, por ejemplo `"Tiempo de ejecución agotado (10 s)"`); se limpia
al volver a correr el test o cuando pasa.

**WebSocket de test (US 9).** Misma autenticación que `/snippets/{id}/run` (JWT en `?access_token=`) y
permiso READ sobre el snippet; el test debe ser del snippet. Snippets abre la sesión con Language
(`/languages/{lang}/run`), manda `start` y contesta cada `input-request` con el siguiente elemento de
`inputs` del test. Si se acaban los inputs corta la ejecución y el test termina `FAILED` con
`"El test no tiene suficientes inputs"`. El cliente puede mandar `{"type":"stop"}` para abortar
(se cierra con 1000, sin resultado ni cambio de estado). Mensajes del servidor:
- `{"type":"output","value":"<línea>"}` por cada salida, apenas ocurre.
- `{"type":"result","testId","status":"PASSED"|"FAILED","expectedOutputs","actualOutputs","error":null|{rule,message,line,column}}`
  al final y cierre 1000. `PASSED` si `actualOutputs` es igual a `expectedOutputs` (orden y tamaño) y no hay
  error. Se persiste `lastStatus`.
- `{"type":"error","message"}` ante problemas de infraestructura (snippet/test inexistente, sin permiso,
  Language caído u ocupado, timeout `RUN_IDLE_TIMEOUT`) y cierre (1008 si identidad/permiso/inexistente, 1011 el resto).

**Tests automáticos (US 16, D13).** Al actualizar el contenido de un snippet, el `PUT` marca todos sus
tests `PENDING` en la misma transacción y responde sin esperar; después del commit se publica una tarea
`TEST` por test en Redis Streams y Language la procesa (`ResultsConsumer` aplica `PASSED`/`FAILED`). Un test
que falla no frena a los demás ni afecta al update. El reaper re-encola los `PENDING` pasado `TASK_TIMEOUT`
(hasta 3 veces; después `FAILED`), así que ninguno queda `PENDING` para siempre. La UI hace polling de
`GET /snippets/{id}/tests`.

### Reglas y lenguajes
| Método | Path | Descripción |
|---|---|---|
| `GET` | `/rules/{language}/lint` | Ver reglas de lint (default si no hay guardadas) |
| `PUT` | `/rules/{language}/lint` | Guardar reglas de lint y encolar el re-lint de los snippets del lenguaje. Responde **202** `{language, kind, config, queued}` |
| `GET` | `/rules/{language}/format` | Ver reglas de formato |
| `PUT` | `/rules/{language}/format` | Guardar reglas de formato y encolar el re-formateo. Responde **202** `{language, kind, config, queued}` |
| `GET` | `/languages` | Lenguajes y versiones disponibles (proxy) |

El lint y el formato masivos son asíncronos (D14): los snippets quedan `PENDING`
(`lint_status` / `format_status`), los workers de Language procesan las tareas desde Redis
Streams y Snippets consume los resultados. Ver `docs/design-decisions.md`.
Los demás parámetros (`tasks.claim-idle`, `tasks.claim-interval`, `tasks.max-deliveries`,
`tasks.max-requeues`) están en `application.yml` y se pueden pisar con las variables de entorno
de Spring (por ejemplo `TASKS_MAX_DELIVERIES`).

### Revalidación por versión del motor

Al arrancar y cada `ENGINE_CHECK_INTERVAL`, `EngineVersionWatcher` compara la `engineVersion` de cada
lenguaje (`GET /languages`) con la última guardada en `language_engine_version`. Si difiere o no hay
fila (lenguaje visto por primera vez), encola un LINT por snippet con las reglas de su owner por el
mismo pipeline asíncrono de las reglas (pasan a `PENDING`; un código inválido termina en `FAILED`
con las violaciones de sintaxis) y guarda la versión nueva. Si Language no responde, reintenta en el
próximo tick.

### Métricas de saturación de Redis

`RedisSaturationReporter` registra, cada `REDIS_METRICS_INTERVAL` y si `REDIS_METRICS_ENABLED=true`,
un evento custom de New Relic (`NewRelic.getAgent().getInsights().recordCustomEvent`; sin el agente
adjunto las llamadas no hacen nada). Nunca lanza: si Redis falla loguea WARN una vez por racha de
fallos y sigue en el próximo tick. Un stream o grupo inexistente cuenta como 0.

Evento `RedisSaturation`:

| Atributo | Tipo | Descripción |
|---|---|---|
| `usedMemoryBytes` | long | `used_memory` de `INFO memory` |
| `maxMemoryBytes` | long | `maxmemory` (0 = sin límite) |
| `memoryUsedRatio` | double 0..1 | `used / max`; se omite si `maxmemory` es 0 |
| `tasksStreamLength` | long | `XLEN` del stream de tareas (`REDIS_STREAM_TASKS`) |
| `resultsStreamLength` | long | `XLEN` del stream de resultados (`REDIS_STREAM_RESULTS`) |
| `deadLetterLength` | long | `XLEN` del dead-letter de los workers (`REDIS_STREAM_DEAD_LETTER`, default `tasks:printscript:dead`); 0 si no existe |
| `tasksPending` | long | pendientes (XPENDING) del grupo `language-workers` en el stream de tareas |
| `resultsPending` | long | pendientes del grupo `REDIS_RESULTS_GROUP` en el stream de resultados |

## Códigos de error

| HTTP | `error` | Cuándo |
|---|---|---|
| 400 | `BAD_REQUEST` | body / params inválidos |
| 400 | `UNSUPPORTED_LANGUAGE` | lenguaje o versión no soportados |
| 401 | `UNAUTHENTICATED` | sin identidad o token inválido |
| 403 | `FORBIDDEN` | tiene rol pero no alcanza para la acción, o (con `AUTH_SCOPES_MODE=enforce`) al token le falta el scope |
| 404 | `NOT_FOUND` | snippet / test inexistente, o sin ningún rol (D04) |
| 409 | `ALREADY_SHARED` | ya compartido |
| 422 | `INVALID_SNIPPET` | el código no pasa `validate` (`details` con los errores) |
| 422 | `EXECUTION_TIMEOUT` | Language cortó la ejecución del código por tiempo (mensaje de Language) |
| 502 | `DOWNSTREAM_ERROR` | Language, Permission o Assets caídos, con timeout o con 5xx |
| 503 | `SERVICE_UNAVAILABLE` | el circuit breaker de ese servicio está abierto: se falla rápido, reintentar en unos segundos |

## Entrega y releases

- Los PRs van a `dev`. Un push a `dev` corre los tests, publica `ghcr.io/tp1-2-ingsis/snippet-service:dev-<sha7>`
  y `:dev`, y despliega en el entorno de dev.
- **Pasar a prod** = fast-forward de `main` a `dev` (mismo SHA):
  ```bash
  git checkout main && git merge --ff-only origin/dev && git push origin main
  ```
  El pipeline de `main` corre los tests y, si existe `:dev-<sha7>`, lo re-etiqueta como `:<sha7>` y
  `:latest` **sin reconstruir** (la imagen de prod es exactamente la probada en dev). Si no existe
  (hotfix directo a `main`) avisa con un warning y construye como antes.
- El deploy (`docker service update --detach=false`) espera al rolling update y falla el job si Swarm
  terminó en `rollback_completed`, `rollback_paused` o `paused`.
- **Release SemVer**: con el commit ya en `main` y su imagen `:<sha7>` publicada,
  ```bash
  git tag -a v1.1.0 -m "v1.1.0" <sha-de-main> && git push origin v1.1.0
  ```
  `release.yml` verifica que el tag apunte a un commit de `main`, re-etiqueta `:<sha7>` como
  `:1.1.0` (falla si `:<sha7>` no existe) y crea el GitHub Release con notas generadas
  (categorías en `.github/release.yml`). La versión del build (`build.gradle`) es `1.1.0`; subirla
  en el PR que prepara la próxima release.

## Arquitectura

Un paquete por capacidad (`snippet`, `rules`, `sharing`, `download`, `tests`,
`languages`), más `common` (identidad y errores), `clients` (Language, Permission) y
`authorization`. El contenido de los snippets se accede solo vía `SnippetStorage` (D06)
para poder moverlo a un bucket más adelante. La autorización siempre se consulta a
Permission Service (D05). Las decisiones de diseño están en `docs/design-decisions.md`
y el plan de implementación en `docs/implementation-plan.md`.
