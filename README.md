# 💊 DoseRunner

Hospital medication logistics: a nurse orders a medication, a pharmacist validates it, an autonomous robot
carries it to the ward, and every handoff is signed in a tamper-evident custody ledger.

Programming Frameworks project (IA3) · Spring Boot 4.1 · Java 25 · Istio · Avro · ActiveMQ Artemis · FFM · ROSJava

## Modules

| Module                 | Owner | What                                                                 | Port |
|------------------------|-------|----------------------------------------------------------------------|------|
| `contracts`            | B     | Avro schemas + gRPC descriptors (frozen, change = PR approved by 4)  | —    |
| `commons`              | joint | Pyramid transversal layer: dto, sec, trace, util, `logback-spring.xml` | —    |
| `test-support`         | joint | `TestJwt`: sign test tokens, test 401/403 without identity (test scope) | —    |
| `commons-native`       | D     | FFM bindings: libsodium, libroute                                    | —    |
| `identity-service`     | A     | users, roles, JWT RS256 + JWKS                                       | 8081 |
| `order-service`        | B     | orders, validation, stock, formulary, saga state                     | 8082 |
| `dispatch-service`     | C     | fleet, missions, `DispatchStrategy` SPI, gRPC server                 | 8083 |
| `dispatch-strategy-v2` | C     | load-aware strategy plugin (ServiceLoader)                           | —    |
| `custody-service`      | D     | signed hash-chained ledger + `/verify`                               | 8084 |
| `robot-sim`            | C     | pure-Java fallback robot                                             | 8085 |
| `ros-bridge`           | R     | ROSJava node + turtlesim (separate Gradle/Java 11 build)             | —    |
| `native/`              | D     | `libroute.c` (A* in C)                                               | —    |
| `deploy/`              | A (C: artemis) | compose, k8s, istio, artemis                                | —    |

Every service follows the same Pyramid: `pres/ → facade/ → bo/ → dao/` (+ `config/`).

## Prerequisites
- JDK 25 (`java -version`) — Maven is **not** required, use the wrapper `./mvnw`
- Docker with Compose v2

## Build & test
```bash
./mvnw verify            # Windows: mvnw.cmd verify
```

## Run the local stack
```bash
sh deploy/compose/gen-jwt-key.sh          # once: identity-service signing key (gitignored, never commit it)
docker compose -f deploy/compose/docker-compose.yml up --build -d
curl http://localhost:8082/actuator/health      # {"status":"UP",...}
docker compose -f deploy/compose/docker-compose.yml logs -f order-service   # JSON logs with traceId
sh deploy/compose/week1-gate.sh            # end-to-end check: login → order → UI validation → Artemis → robot moves
```
| What            | URL / port                                   |
|-----------------|----------------------------------------------|
| Postgres        | `localhost:5432` — DBs `identity`, `orders`, `fleet`, `custody` (user = db name, dev password = db name) |
| Artemis console | http://localhost:8161 (`artemis` / `artemis`) |
| Services        | 8081–8084                                    |

Dev credentials are defaults only; override them with env vars or a local `.env` (gitignored).

## Tracing & errors (from `commons`, auto-configured)
- `CorrelationIdFilter`: trace id from `traceparent` → `x-request-id` → generated; put in the MDC as `traceId`,
  echoed in the `x-request-id` response header.
- Logs: readable text by default, JSON when the `prod` profile is active (compose sets it).
- Errors: every REST error is an `ApiError` JSON body carrying the `traceId`.

## Security (from `commons/sec`, auto-configured)
- **Opt in** by adding `spring-boot-starter-security-oauth2-resource-server` to your service POM. Compose already sets
  `DOSERUNNER_SECURITY_JWKSURI`; for a local run set `doserunner.security.jwks-uri: http://localhost:8081/.well-known/jwks.json`.
- You then get: RS256 validation against identity's JWKS + issuer check, `roles` claim → `ROLE_*`
  (`@PreAuthorize("hasRole('NURSE')")` works, method security is already on), a stateless chain, and 401/403 as `ApiError`.
- Public without a token: `/actuator/health/**`, `/actuator/info`, `/error`, `/.well-known/**`, plus your
  `doserunner.security.public-paths`.
- **Enabled in (I2):** identity, order, dispatch, custody. robot-sim has no HTTP API. The JWT `sub` (user id) is the
  actor: order-service stores it as `nurseId` / `pharmacistId`, and `X-User-Id` can no longer override it.
- **UI pages (week 3):** one login at identity's `/login`. It sets the `DR_TOKEN` cookie (the same RS256 JWT,
  HttpOnly, SameSite=Lax) and sends each role to its page: nurse `/ui/orders/new`, pharmacist `/ui/pharmacy/queue`,
  operator `/ui/fleet`, auditor `/ui/audit`, admin `/ui/admin/users`. order, dispatch and custody list their pages in
  `doserunner.security.ui-paths`; commons reads the cookie there and redirects to `/login` without a valid one.
  Behind the Istio gateway every page shares one origin, so the cookie reaches all of them.
- **Tests:** add `test-support` (scope `test`), `@Import(TestJwtConfiguration.class)`, then
  `.header("Authorization", TestJwt.bearer("NURSE"))`. Also `TestJwt.expired(...)`. No identity-service needed.
- **Rate limit** (every service, no opt-in needed): a token bucket per user (JWT `sub`) or per IP when anonymous.
  The default is 200 burst + 200/min. Over the limit you get **429** + `Retry-After` + `ApiError`. Configure it with
  `doserunner.ratelimit.{capacity,refill-per-minute,enabled}`.

### Dev users (seeded by identity-service Flyway `V2`, dev only)
`nurse`, `pharmacist`, `operator`, `auditor`, `admin`: one role each (the name says which). Password for all of them: `DoseRunner-2026`.
```bash
curl -s -X POST localhost:8081/auth/login -H 'Content-Type: application/json' \
     -d '{"username":"nurse","password":"DoseRunner-2026"}'     # → {"accessToken":"…","tokenType":"Bearer","expiresIn":900}
```

## REST endpoints (frozen at `v0.1-contracts`)

Roles: `NURSE`, `PHARMACIST`, `OPERATOR`, `AUDITOR`, `ADMIN`. All routes except the `public` ones need
`Authorization: Bearer <JWT>` issued by identity-service. Errors use the `ApiError` body.
Istio routes the gateway by prefix: `/auth`, `/admin` → identity · `/orders`, `/pharmacy`, `/formulary` → order ·
`/fleet` → dispatch · `/custody` → custody.

### identity-service (A) — 8081
| Method | Path | Role | Body → Response |
|---|---|---|---|
| POST | `/auth/login` | public | `{username, password}` → `{accessToken, tokenType, expiresIn}` |
| GET | `/.well-known/jwks.json` | public | → JWKS (RS256 public key) |
| GET | `/auth/me` | any | → `{id, username, roles[]}` |
| GET | `/admin/users` | ADMIN | → `[{id, username, roles[], enabled}]` |
| POST | `/admin/users` | ADMIN | `{username, password, roles[]}` → 201 user |
| PUT | `/admin/users/{id}/roles` | ADMIN | `{roles[]}` → user |
| PATCH | `/admin/users/{id}` | ADMIN | `{enabled}` → user |

### order-service (B) — 8082
| Method | Path | Role | Body → Response |
|---|---|---|---|
| POST | `/orders` | NURSE | `{patientRef, drugCode, qty, ward, room?}` → 201 order (status `PLACED`) · 409 if not enough stock · optional header `Idempotency-Key`: the same key again returns the same order (200), a different order under that key is 409 |
| GET | `/orders/{id}` | NURSE, PHARMACIST, AUDITOR | → order + status + ETA |
| GET | `/orders/{id}/eta` | NURSE, PHARMACIST | → `{source, etaSeconds, robotId, message}`, gRPC `GetEta` behind a circuit breaker ("ETA unknown, order queued" when dispatch is down) |
| GET | `/orders?status=&ward=` | NURSE, PHARMACIST | → page of orders |
| POST | `/orders/{id}/delivery` | NURSE | `{robotId}` → 200, publishes `DeliveryConfirmed` |
| GET | `/pharmacy/queue` | PHARMACIST | → orders in `PLACED` |
| POST | `/pharmacy/orders/{id}/validate` | PHARMACIST | → 200 (`VALIDATED`), publishes `OrderValidated` + schedules `DispatchTimedOut` |
| POST | `/pharmacy/orders/{id}/reject` | PHARMACIST | `{reason}` → 200 (`CANCELLED`), stock released |
| POST | `/pharmacy/orders/{id}/pickup` | PHARMACIST | `{robotId}` → 200, publishes `PickupConfirmed` |
| GET | `/formulary` | any | → drugs (cached) |
| GET | `/formulary/{code}` | any | → drug (cached) |
| PUT | `/formulary/{code}` | PHARMACIST | `{name, form, controlled}` → drug, evicts the cache |
| GET | `/pharmacy/stock` | PHARMACIST | → `[{drugCode, available, reserved}]` |

Order status: `PLACED → VALIDATED → ASSIGNED → PICKED_UP → DELIVERED`, plus `MANUAL_DELIVERY` and `CANCELLED`.

### dispatch-service (C) — 8083 (+ gRPC 9090)
| Method | Path | Role | Body → Response |
|---|---|---|---|
| GET | `/fleet/robots` | OPERATOR, PHARMACIST | → `[{robotId, x, y, battery, status}]` |
| GET | `/fleet/robots/{id}` | OPERATOR | → robot + current mission |
| GET | `/fleet/missions?status=` | OPERATOR | → missions |
| GET | `/fleet/missions/{id}` | OPERATOR, AUDITOR | → mission + path |
| POST | `/fleet/missions/{id}/abort` | OPERATOR | `{reason}` → 200, publishes `MissionAborted` |
| GET | `/fleet/dlq` | OPERATOR | → messages currently in the DLQ |
| GET | `/fleet/strategy` | OPERATOR | → `{name, version}` of the active `DispatchStrategy` |
| gRPC | `FleetService/GetEta` | order-service SA | `EtaRequest` → `EtaReply` |
| gRPC | `FleetService/ReserveRobot` | order-service SA | `ReserveRequest` → `ReserveReply` |

### custody-service (D) — 8084
| Method | Path | Role | Body → Response |
|---|---|---|---|
| GET | `/custody/orders/{orderId}` | AUDITOR, PHARMACIST | → chain `[{seq, type, actorId, robotId, ts, payloadHash, prevHash, signature}]` |
| GET | `/custody/orders/{orderId}/verify` | AUDITOR | → `{valid, links, brokenAtSeq?, reason?}` |
| GET | `/custody/public-key` | AUDITOR | → Ed25519 public key (base64), for offline verification |

There is **no write endpoint**: ledger links are created only from Artemis events (ADR 0001 §12).

### MVC pages (Thymeleaf)
`/login`, `/ui/admin/users` (identity) · `/ui/orders/new`, `/ui/orders/{id}`, `/ui/pharmacy/queue` (order) ·
`/ui/fleet` (dispatch) · `/ui/audit/{orderId}` (custody).

## Messaging
Artemis addresses, queues and message properties are locked: see [deploy/artemis/README.md](deploy/artemis/README.md)
and [contracts/src/main/avro/README.md](contracts/src/main/avro/README.md).

## Test pyramid
![Test pyramid: 530 unit, 209 integration, 3 end-to-end](docs/test-pyramid.svg)

Counted on 2026-12-25 from the Surefire (`*Test`) and Failsafe (`*IT`) totals of `./mvnw verify` in CI on `develop`
(`6f7b4ff`), plus the tests added by the order idempotency change; skipped tests excluded. Integration tests start
PostgreSQL and Artemis with Testcontainers and the real `deploy/artemis/broker.xml`.

| Module | Unit | Integration |
|---|---:|---:|
| contracts | 43 | 0 |
| commons / test-support / commons-native | 42 | 0 |
| identity-service | 46 | 0 |
| order-service | 131 | 78 |
| dispatch-service + dispatch-strategy-v2 | 180 | 120 |
| custody-service | 37 | 3 |
| robot-sim | 51 | 8 |
| **Total** | **530** | **209** |

End to end, against the running stack: `deploy/compose/week1-gate.sh` (login → order → validation → Artemis →
robot, one traceId), `deploy/compose/test-e2e.sh` (17-step happy path and scenarios A–I on Compose) and
`deploy/istio/verify.sh` (mTLS, JWT, AuthorizationPolicy 403s, and in step 5 the week 3 UI login, canary and rate
limit). custody-service and the native routing tests need Linux libraries (libsodium, libroute): CI runs them.

## Avro: schemas, evolution and size
All messages on Artemis and both gRPC calls are Avro (`contracts/src/main/avro`, frozen at `v0.1-contracts`;
`DispatchDecision` added with the review of all owners). Details: [docs/NicheIntegration-avro.md](docs/NicheIntegration-avro.md).

| Folder | Schemas | Carried by |
|---|---|---|
| `events/` | OrderPlaced, OrderValidated, RobotAssigned, DispatchTimedOut, DispatchDecision, PickupConfirmed, DeliveryConfirmed, MissionAborted | `doserunner.events` (multicast, one queue per service) |
| `robot/` | MissionCommand, RobotTelemetry | `robot.commands` (anycast), `robot.telemetry` (multicast) |
| `grpc/` | EtaRequest/EtaReply, ReserveRequest/ReserveReply | `FleetService` on dispatch:9090 (Avro marshaller, no protobuf) |
| `common/` | OrderRef, RobotRef, Location, GridPoint | embedded in the others |

**Wire format.** Single-object encoding: 2 magic bytes + the 8-byte CRC-64-AVRO fingerprint of the writer schema +
the binary body. A consumer looks up the writer schema by its fingerprint (`ContractCatalog`) and refuses unknown ones.
JMS headers `eventType`, `orderId`, `traceId` let Artemis filter without decoding; order-service checks that they
match the body before any effect.

**Evolution.** Producers and consumers upgrade at different times, so every change must stay backward compatible
(a new reader reads old data):

- allowed: add a field **with a default**, add an enum symbol with an enum default, widen `int` → `long`, remove a field
  that had a default;
- refused: add a field without a default, rename without an alias, narrow a type.

`RobotTelemetryEvolutionTest` proves v1 ↔ v2 in both directions and that a v3 with a field without a default is
rejected. The CI job **`avro-compat`** runs `SchemaCompatibilityGateTest` on every PR against the `.avsc` of `develop`;
the branch [`demo/breaking-schema`](../../tree/demo/breaking-schema) adds `RobotTelemetry.floor` without a default and
fails with `READER_FIELD_MISSING_DEFAULT_VALUE at /fields/4 (floor)`.

**Why Avro rather than JSON** (measured by `RobotTelemetrySizeTest`, one telemetry `R-01 (12,7) 85 %`):

| Encoding | Bytes |
|---|---|
| JSON `{"robotId":"R-01","x":12,"y":7,"battery":85}` | **44** |
| Avro binary body | **9** |
| Avro single-object (body + 10-byte header, what we send) | **19** |

The body is 5× smaller because field names are never sent: the schema carries them. For 20 robots at one telemetry
per second that is 22.8 KB/min instead of 53.2 KB/min. The schema also gives a compile-time type, defaults and a
compatibility check, which JSON does not.

## Architecture
Source: [docs/architecture.puml](docs/architecture.puml) (render with `plantuml -tpng docs/architecture.puml`).
Five services behind one Istio gateway, Avro on every message and gRPC call, Artemis for the saga's events and the
robot commands, FFM for the native crypto and route planner, one PostgreSQL database per service.

| Decision | ADR |
|---|---|
| Contracts v0.1 | [0001](docs/adr/0001-contracts-v0.1.md) |
| Initial dispatch acceptance | [0002](docs/adr/0002-initial-dispatch-acceptance.md) |
| Artemis rather than Kafka | [0003](docs/adr/0003-artemis-over-kafka.md) |
| Avro rather than Protobuf on gRPC | [0004](docs/adr/0004-avro-over-protobuf-for-grpc.md) |
| FFM rather than JNI | [0005](docs/adr/0005-ffm-over-jni.md) |
| Resilience in the app and in the mesh, retries capped | [0006](docs/adr/0006-resilience-app-vs-mesh.md) |

## Docs
- [CONTRIBUTING.md](CONTRIBUTING.md) — branches, Conventional Commits, review rules, Definition of Done
- [docs/qa-prep.md](docs/qa-prep.md) — expected questions for the demo, with where to point in the repo
- `docs/adr/` — architecture decision records
- `docs/journal/` — weekly journals
- `docs/NicheIntegration-*.md` — one per niche technology
