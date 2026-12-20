# DoseRunner — Week 1–2 engineering audit

Scope: the integration branch `claude/doserunner-audit-integration-a13f14`, built from
`avro/c021-replacement` (contains `develop`, `artemis/week2`, `avro/week2-saga`) merged with
`artemis/week2-c020` (C020 robot breakdown, C022 fleet DLQ). Not merged: `avro/week3-hardening` (Week 3 work)
and `demo/breaking-schema` (marked DO NOT MERGE). Flyway versions were checked across the merge: no collision
(order V1–V8, dispatch V1–V5, custody V1, identity V1–V2).

Toolchain used for every build and test in this audit: Maven 3.9.16 + Eclipse Temurin 25 inside
`deploy/toolchain/` (the host has only JDK 21/24; Java 21 was not substituted).

Severity: **P0** breaks a Week 1/2 acceptance flow or loses data · **P1** security or correctness risk on a
demonstrated path · **P2** robustness / operability gap · **P3** hygiene.
Status: **FIXED** (code + test in this branch) · **OPEN** (documented, not fixed here) · **ACCEPTED** (deliberate
shortcut, documented trust assumption).

## 1. Findings

| ID | Class | Sev | Module | Status |
|----|-------|-----|--------|--------|
| B1 | BUG | P0 | order-service | FIXED |
| B2 | BUG | P0 | dispatch-service | FIXED |
| M1 | MISSING | P0 | custody-service | FIXED |
| M2 | MISSING | P0 | commons-native / dispatch | FIXED |
| B3 | BUG | P1 | commons | FIXED |
| S1 | SYSTEM | P1 | deploy/compose | FIXED |
| S2 | SYSTEM | P1 | commons logging | FIXED |
| SEC1 | ARCHITECTURE | P1 | order/dispatch/custody UI | OPEN |
| S3 | SYSTEM | P2 | deploy/compose | FIXED |
| S4 | SYSTEM | P2 | deploy/compose | FIXED |
| M3 | MISSING | P2 | dispatch-service REST | FIXED (read-only part) |
| M4 | MISSING | P2 | robot-sim | FIXED |
| M5 | MISSING | P2 | contracts / Avro | OPEN |
| A1 | ARCHITECTURE | P2 | gRPC | ACCEPTED (Week 3) |
| A2 | ARCHITECTURE | P2 | order-service | OPEN |
| A3 | ARCHITECTURE | P2 | custody-service | ACCEPTED |
| A4 | ARCHITECTURE | P3 | dispatch-service | ACCEPTED |
| A5 | ARCHITECTURE | P3 | robot-sim | ACCEPTED |
| T1 | TEST | P1 | whole system | FIXED |
| T2 | TEST | P2 | order-service | FIXED |
| T3 | TEST | P3 | robot-sim | FIXED |
| H1 | SYSTEM | P3 | config | OPEN |

### B1 — Order events lost when the broker is unavailable (P0, FIXED)
- **File**: `order-service/.../messaging/OrderEventPublisher.java` (before this branch).
- **Root cause**: `OrderPlaced`, `OrderValidated`, `PickupConfirmed`, `DeliveryConfirmed` were sent in an
  `afterCommit` callback and any `JmsException` was caught and logged. A test
  (`aBrokerFailureIsLoggedAndNotPropagated`) asserted that behaviour. `OrderPlaced`/`OrderValidated` also got a
  fresh random `eventId` on each send.
- **Consequence**: one broker hiccup after the DB commit loses the event for good: dispatch never sees the
  validation, the order stays `VALIDATED` forever (until the dispatch timeout makes it `MANUAL_DELIVERY`), custody
  never signs the step. No retry, no record.
- **Correction**: transactional outbox. `OrderEventOutbox.stage(...)` (`@Transactional(MANDATORY)`) writes the
  encoded Avro payload with a stable `eventId` into `order_event_outbox` (V8) in the business transaction.
  `OrderEventRelay` drains it (per-order FIFO, `FOR UPDATE SKIP LOCKED`), sends in its own JMS transaction
  (`OrderEventPublicationFacade`, `NOT_SUPPORTED`), then marks the row sent. Broker failure → `attempts++`,
  `last_error`, retried. Crash between JMS commit and DB commit → resend with the same `_AMQ_DUPL_ID =
  order-event:<eventId>`, dropped by Artemis duplicate detection (and by every consumer's inbox, since the
  `eventId` is the stored one). A health indicator `orderEventOutbox` reports backlog and oldest age.
- **Tests**: `OrderEventOutboxIT` (real PostgreSQL + Artemis): not sent before relay; broker failure → FAILED,
  still pending, retry succeeds; re-relay after a lost DB commit → one message only. `OrderEventPublisherTest`
  rewritten to assert headers, persistence, duplicate id and session commit.

### B2 — Missions never complete; the fleet is exhausted after three deliveries (P0, FIXED)
- **Files**: `deploy/artemis/broker.xml` (dispatch queue filter), `dispatch-service/.../facade/DispatchFacade.java`.
- **Root cause**: nothing ever set a mission to `COMPLETED` or returned its robot to `IDLE`.
  `DeliveryConfirmed` was not in the `dispatch-service` queue filter and had no handler, although the contract's
  doc says "dispatch-service closes the mission".
- **Consequence**: each delivered order kept its robot `BUSY`. With the three seeded robots, the fourth
  validated order found no eligible robot, retried and went to the DLQ.
- **Correction**: `DeliveryConfirmed` added to the filter; `DeliveryConfirmedListener` (pres) →
  `MissionCompletionFacade` (inbox dedupe on `eventId` with payload hash, conflicting replays rejected) →
  `DispatchFacade.complete` (under the fleet lock: active mission → `COMPLETED`, robot → `IDLE` when it has no
  other active mission; a wrong robot is rejected and rolled back; a replay after completion is a no-op).
- **Tests**: `DispatchMessagingIT.deliveryOverRealBrokerCompletesMissionAndFreesRobotForLaterOrders` (fleet
  exhausted → delivery sent twice over the real broker → one inbox row, mission COMPLETED, robot IDLE, the next
  order gets that robot; wrong robot rejected). Filter assertions updated in `ArtemisBrokerIT`/`ArtemisHaIT`.
  E2E happy path step 15.

### M1 — Custody ledger was never fed by the saga (P0, FIXED)
- **Root cause**: custody-service had no Artemis consumer; links only came from `DemoChainSeeder`.
- **Correction**: `CustodyEventListener` (pres, durable `doserunner.events::custody-service`, transacted, one
  consumer to keep per-order append order) → `CustodyEventFacade` maps `OrderPlaced`, `OrderValidated`,
  `DispatchDecision(ACCEPTED)` (not raw `RobotAssigned` proposals), `PickupConfirmed`, `DeliveryConfirmed`,
  `MissionAborted` to signed links. Duplicates are absorbed by the `UNIQUE(event_id)` link constraint.
- **Tests**: `CustodyMessagingIT` (real Artemis with the deployed `broker.xml` + PostgreSQL): saga → chain with
  duplicates ignored and `verify` valid; `MissionAborted` link; SQL tampering → `valid=false`,
  `brokenAtSeq=2`. E2E steps 16, scenarios B, F, H.

### M2 — No FFM binding for libroute; dispatch used Manhattan distance (P0, FIXED)
- **Root cause**: `native/libroute.c` existed with C tests but no Java binding; `NativeRoutePlanner` was an
  inactive adapter and `ManhattanRoutePlanner` was hard-wired. No upcall anywhere.
- **Correction**: `route_cb()` in libroute asks a callback `blocked(x, y)` lazily (each cell at most once);
  `LibRoute` (commons-native) binds `route` and `route_cb`, builds the upcall stub in a confined arena, carries a
  Java exception raised inside the upcall out of the native frame and rethrows it. `RoutingConfiguration`
  selects `dispatch.routing.planner=native|manhattan`; unknown values fail start-up; the Manhattan fallback is
  explicit and logged at WARN; the active planner is exposed in `/actuator/info`. Compose runs `native`.
- **Tests**: `native/test_route.c` (callback path equals buffer path, each cell asked once, NULL callback and
  bad starts rejected, `-Werror`); `LibRouteTest` (detour, upcall = buffer route, unreachable, bad args,
  exception from the upcall surfaces with its cause); `NativeRoutingTest` (PHARMACY→CARDIO-2 passes the wall
  gap at (10,7): ETA 23 vs Manhattan 15; wall destination rejected; unknown planner fails). E2E step 3 and 9.

### B3 — HTTP error contract leaks and 500s (A1 follow-up) (P1, FIXED)
- **File**: `commons/.../web/GlobalExceptionHandler.java`.
- **Root cause**: malformed JSON and path/parameter type mismatches fell through to the 500 handler;
  `IllegalArgumentException` returned its message to the client.
- **Correction**: `HttpMessageNotReadableException` → 400 "Malformed request body"; `TypeMismatchException` →
  400 naming the parameter only; `IllegalArgumentException` → 400 "Invalid request", message logged only.
  Security errors already use the same `ApiError` (with `traceId`) through `ApiErrorSecurityHandler`.
  identity-service relied on IAE text for its user-facing password-policy and role errors; those now raise
  `ResponseStatusException(400, ...)` from the facade (`UserAdminFacade`, `UserMapper`), identity's existing
  convention for client errors, so the messages stay deliberate and every other IAE stays opaque.
- **Tests**: three new cases in `GlobalExceptionHandlerTest`; E2E scenario A (malformed JSON → 400).

### S1 — PostgreSQL init script read passwords the container never received (P1, FIXED)
- **File**: `deploy/compose/docker-compose.yml`, `deploy/compose/postgres/init-databases.sh`.
- **Root cause**: the init script creates the four service users from `*_DB_PASSWORD`, but those variables were
  only set on the services, not on `postgres`. Overriding a password produced a user whose password differed
  from what the service used.
- **Correction**: the four variables are passed to `postgres`; `.env.example` documents them. Note: they apply
  only when the `pgdata` volume is created.

### S2 — DEBUG logging forced in production (A3) (P1, FIXED)
- `commons/src/main/resources/logback-spring.xml`: `tn.rnu.eniso.doserunner` at DEBUG is now limited to
  `!prod`. Compose runs `prod` (JSON logs).

### SEC1 — Thymeleaf UIs are public, including mutating POSTs (P1, OPEN)
- **Files**: `order-service`, `dispatch-service`, `custody-service` `application.yml`
  (`doserunner.security.public-paths: /ui/**`), `order/pres/CurrentActor.java`.
- **Root cause**: the UI login across services is a pending team decision (comments in the YAML). Meanwhile
  `/ui/orders/new` and `/ui/pharmacy/orders/{id}/validate|reject` act as the configured demo nurse/pharmacist
  without authentication; with `user-header-enabled` any caller may claim an identity through `X-User-Id`.
  `week1-gate.sh` validates through that unauthenticated UI path.
- **Consequence**: anyone who can reach port 8082 can place and validate orders, including controlled drugs.
  The REST API is not affected (Bearer JWT + role checks, verified in E2E scenario A).
- **Proposed correction**: identity-service sets the issued JWT in an `HttpOnly; SameSite=Strict` cookie on UI
  login; a commons `BearerTokenResolver` accepts that cookie for `/ui/**` only (CSRF token required on UI POSTs);
  `/ui/**` leaves the public paths and uses the same role rules as the REST API; `CurrentActor` drops the header
  path outside tests; `week1-gate.sh` validates through REST. Not done here because it is a cross-service design
  change the team has explicitly reserved.

### S3 — Services did not reconnect to a restarted broker (P2, FIXED)
- Compose broker URL now carries `reconnectAttempts=-1` (established connections survive a broker restart)
  with capped back-off, and `initialConnectAttempts=0`: a new connection fails fast instead of blocking, since
  the outboxes and the listener containers already retry. An infinite initial connect was tried first and
  rejected: it made `/actuator/health` (which opens a JMS connection) hang indefinitely when no broker was
  reachable, which is how custody's smoke test hung. Verified by E2E scenario H (broker restart in the middle
  of a saga) with the final setting.

### S4 — Broker state was not persistent (P2, FIXED)
- Artemis now keeps `/var/lib/artemis-instance` in the `artemis-instance` volume (journal, paging, large
  messages, DLQ). `start-broker.sh` rewrites `etc/broker.xml` from `etc-override` at each start, so config
  changes still apply. Verified by scenario H (custody queue survives the restart).

### M3 — README documents `/fleet/*` REST endpoints that did not exist (P2, FIXED read-only)
- Added `GET /fleet/robots` (OPERATOR, PHARMACIST), `GET /fleet/missions` (OPERATOR, active missions),
  `GET /fleet/dlq` (OPERATOR); strategy and planner are in `/actuator/info`.
- Still OPEN: `GET /fleet/robots/{id}`, `GET /fleet/missions/{id}`, `POST /fleet/missions/{id}/abort`. The abort
  needs a dispatch-originated `MissionAborted` path through the outbox and the order arbitration; it was not
  rushed in.

### M4 — No way to trigger a robot breakdown on demand (P2, FIXED)
- robot-sim: `POST /sim/robots/{id}/battery?level=N` and `GET /sim/robots/{id}`, only when
  `sim.control-enabled=true` (default false; compose sets it for the dev stack). The battery rule stays in
  `SimulatedRobot`. Test: `SimulationFleetTest.forcedLowBatteryBreaksDownTheActiveMissionOnTheNextTick`;
  E2E scenario D.

### M5 — Avro v2 never runs in production (P2, OPEN)
- `RobotTelemetry` v2 exists only as a test fixture; producers emit v1 and dispatch's codec registers only v1,
  so a v2 message would fail on its unknown fingerprint. Correction: promote v2 in `contracts`, register v1 as a
  historical writer schema in `AvroMessageCodec` so readers resolve both; E2E scenario I then sends both
  versions. Until then scenario I is reported as SKIP, not PASS.

### A1 — Internal gRPC is plaintext and unauthenticated (P2, ACCEPTED for Week 3)
- `order-service → dispatch-service:9090` (GetEta, ReserveRobot). Port 9090 is not published by compose.
  mTLS is planned with the Week 3 mesh; nothing in Week 1–2 depends on it.

### A2 — `ReserveRobot` is served but never called (P2, OPEN)
- `FleetGrpcService.reserveRobot` + `fleet_reservations` exist and are tested; order-service only calls
  `GetEta`. Either wire it into placement of controlled orders or remove it.

### A3 — Custody verification cannot detect tail truncation (P2, ACCEPTED)
- Trust model: the Ed25519 private key lives outside the database (`custody-keys` volume, 0600), so a DB
  attacker cannot forge or reorder links — any edit, insertion or reordering breaks a signature or a
  `prev_hash`, and `/verify` names the first broken `seq`. Deleting the last links (or the whole chain) leaves a
  shorter, still-valid chain. Mitigation: anchor the latest head hash outside the database (or cross-check the
  expected link count from order-service).

### A4 — Dispatch serialization shortcuts (P3, ACCEPTED)
- One global `dispatch_message_lock` serializes processing and relays; the relay publishes one row per 1 s
  tick. Both are commented `shortcut:` in code. Fine for three robots; revisit before scaling.

### A5 — robot-sim state is volatile (P3, ACCEPTED)
- Accepted missions, abort deliveries and battery state are in memory (`shortcut:` comments). A robot-sim
  restart forgets a breakdown; dispatch still keeps the robot `OFFLINE`.

### T1 — No end-to-end test of Week 1–2 (P1, FIXED)
- `deploy/compose/test-e2e.sh`: 17-step happy path plus scenarios A–I against the compose stack, reading the
  four databases, the broker and the logs. See the final report for results.

### T2 — The order-service test suite enshrined the lost-event bug (P2, FIXED)
- `aBrokerFailureIsLoggedAndNotPropagated` replaced by tests that require the failure to propagate (B1).

### T3 — robot-sim movement IT bounded each telemetry receive at 2 s (P3, FIXED)
- `RobotSimulationIT.brokerBackedMovementTargetingWaitingOrderAndReplay` waited at most 2 s per message
  inside a 12 s loop. After the broker-outage test in the same context, the listener container may still be in
  its recovery back-off, so the first message can take longer; the test failed intermittently. Each receive now
  uses the remaining loop deadline; the assertions on content and order are unchanged.

### T4 — Test fidelity gaps exposed once events went through the outbox (P2, FIXED)
- `DispatchTimeoutIT` ran a bare Artemis container. There the order-service FQQN listener auto-creates
  `doserunner.events` as ANYCAST, so a multicast publish fails until something subscribes to the topic. With
  synchronous publishing the test never noticed; with the outbox the relay retried until the test's own
  subscription added MULTICAST, and a stale `OrderPlaced` then landed in the subscription. The IT now uses
  `ContainersSupport.newBrokerWithDeployedConfiguration()` (the deployed `broker.xml`), as `DispatchArbitrationIT`
  already did, and `place()` waits until the outbox row is sent before the test subscribes.
- `PackagedStrategyStartupIT` gave a forked `java -jar` 45 s to log its startup line; in the Dockerised build
  the packaged app took ~41 s to reach Tomcat and missed the window; the rejection cases' 45 s exit bound failed
  the same way. Both bounds are now 120 s (they end as soon as the line appears or the process exits); the
  assertions on the selected strategy over real gRPC and on startup refusal are unchanged.
- Custody's broker-less smoke test now disables the JMS health indicator, as robot-sim's smoke test already
  did, so `/actuator/health` checks what that test owns.

### H1 — Dev default passwords in `application.yml` (P3, OPEN)
- `identity`/`custody` datasource passwords default to dev values in the YAML; compose overrides them through
  the environment and no private key is committed (`git grep "PRIVATE KEY"` is empty). Prefer no default so a
  missing secret fails fast.

## 2. Previous findings A1–A4 re-checked

| Item | Result |
|------|--------|
| A1 malformed JSON → 400 | FIXED (B3) |
| A1 consistent validation errors | `ApiError` from commons and order-service's handler; same shape |
| A1 IAE must not echo messages | FIXED (B3) |
| A1 security errors same contract | yes, `ApiErrorSecurityHandler` (401/403 with `traceId`) |
| A1 sanitized 500, traceId in errors | yes (`TraceIdErrorAttributes`, handler fallback) |
| A2 compose credentials consistent, `.env` | FIXED (S1), `.env.example` added |
| A2 Flyway, four databases, healthchecks | yes; every service has a readiness healthcheck |
| A3 no DEBUG in prod, JSON logs | FIXED (S2) |
| A3 secrets not committed / logged | no keys in git; JWT key and custody key are mounted secrets/volumes |
| A3 Java 25 runtime | `eclipse-temurin:25.0.5_8-jre`; build image `maven:3.9.16-eclipse-temurin-25` |
| A4 pinned dependencies | versions pinned in the parent POM; images pinned by tag |
| A4 Avro classes | generated by `avro-maven-plugin` in `contracts` |
| A4 native loading | libroute built in the image (C tests must pass), libsodium23 from Ubuntu |
| A4 ROSJava Java 11 isolated | `ros-bridge/` is outside the Maven reactor and excluded from the Docker context |

## 3. Architecture checks

- **Outbox**: order-service (B1, new), dispatch (`dispatch_outbox`, existing), dispatch timeout and decision
  outboxes in order-service (existing). Failure behaviour is tested against real infrastructure for each.
- **Inbox / idempotency**: order-service `processed_event`, dispatch `dispatch_inbox` (with payload hash:
  a replay with the same id but different bytes is rejected), custody `UNIQUE(event_id)`.
- **Saga**: PLACED → VALIDATED → ASSIGNED → PICKED_UP → DELIVERED; MANUAL_DELIVERY on timeout; CANCELLED;
  replacement after `MissionAborted` (ASSIGNED → VALIDATED → ASSIGNED, at most two replacements).
  The RobotAssigned vs DispatchTimedOut race is decided by order-service only (`DispatchArbitrationBO`), which
  answers with `DispatchDecision`; dispatch publishes a `MissionCommand` only after a matching ACCEPTED.
- **Ordering**: `MissionCommand` carries `JMSXGroupID = robotId`; order events relay per-order FIFO. Delivery is
  at-least-once everywhere; duplicates are absorbed by the inboxes. Exactly-once is not claimed.
- **Security**: RS256 JWT from identity-service, JWKS discovery, issuer check, roles NURSE/PHARMACIST/
  OPERATOR/AUDITOR/ADMIN via `@PreAuthorize`; 401/403 as `ApiError`. Gaps: SEC1, A1.
- **Tracing**: `x-request-id` → MDC `traceId` → JMS `traceId` header (order outbox stores it per row) →
  dispatch → `MissionCommand` → robot-sim telemetry and aborts; custody restores it from the header; gRPC via
  interceptors. Checked across five services by E2E step 17.
- **Java 25 / Java 11**: every service on Java 25; the only Java 11 code is `ros-bridge`, built separately.
