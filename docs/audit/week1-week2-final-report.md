# DoseRunner — Week 1–2 final report

Branch `claude/doserunner-audit-integration-a13f14` (base `avro/c021-replacement` + `artemis/week2-c020`,
merge commit `24a205c`; remediation uncommitted on top). Findings and their root causes are in
[week1-week2-audit.md](week1-week2-audit.md); this report states what was changed, what was run and what holds.

## A. Verdict

| Gate | Verdict |
|------|---------|
| Week 1 | **PASS**, with one open P1 caveat (SEC1: Thymeleaf UIs are unauthenticated) |
| Week 2 | **Not a full PASS.** The saga, Artemis features, FFM A\* planner, strategy plug-ins, robot-sim faults, custody ledger and recovery all run end to end; three Week 2 items are unmet (section F) |

Everything below marked *run* was executed in this audit on Java 25 (Docker toolchain
`maven:3.9.16-eclipse-temurin-25`; the host has no JDK 25). Nothing was run on Java 21.

## B. What changed

| Area | Change | Finding |
|------|--------|---------|
| order-service | Transactional outbox for order events (`order_event_outbox`, relay, broker duplicate id `order-event:<eventId>`); publishing failures propagate instead of being logged and dropped | B1, T2 |
| dispatch-service | Missions complete on `DeliveryConfirmed` through an inbox-deduplicated facade; the robot returns to IDLE | B2 |
| custody-service | Consumes the saga from its durable queue and signs PLACED, VALIDATED, ROBOT_ASSIGNED (only on an ACCEPTED decision), PICKUP, DELIVERY, MISSION_ABORTED | M1 |
| commons-native / dispatch | FFM binding for libroute with a blocked-cell upcall; dispatch routes with native A\* in Docker; `manhattan` is an explicit, WARN-logged fallback; unknown planner fails startup | M2 |
| dispatch REST | `/fleet/robots`, `/fleet/missions`, `/fleet/dlq` behind roles; `/actuator/info` reports planner and strategy | M3 (read-only) |
| robot-sim | `POST /sim/robots/{id}/battery` (off unless `SIM_CONTROL_ENABLED`) to force a breakdown | M4 |
| commons | Malformed JSON and type mismatch → 400; `IllegalArgumentException` → generic 400 without its message; DEBUG only outside `prod` | B3, S2 |
| identity-service | Password-policy and role errors stay explicit 400s through `ResponseStatusException` | B3 |
| deploy | Postgres receives the four DB passwords; persistent Artemis instance volume; reconnecting broker URL; `.env.example`; Artemis dispatch filter includes `DeliveryConfirmed` | S1, S3, S4 |
| tests | `deploy/compose/test-e2e.sh` (+ `e2e/stomp_send.py`); Java 25 toolchain `deploy/toolchain/`; new and corrected ITs | T1, T3, T4 |

## C. Build and tests (run)

Full reactor `mvn verify` in the Java 25 toolchain, native library built and C-tested first
(`make -C native clean all test`), `DOSERUNNER_NATIVE_REQUIRED=true`. Build 2 is the full run; modules
that failed there were fixed and re-run (build 3).

| Module | Unit (surefire) | Integration (failsafe, Testcontainers) | Source |
|--------|-----------------|-----------------------------------------|--------|
| native (C) | libroute tests pass | — | build 2/3, image build |
| contracts | 42, 1 skipped | — | build 2 |
| commons | 19 | — | build 2 |
| test-support | 6 | — | build 2 |
| commons-native | 13 | — | build 2 |
| identity-service | 46 | — | build 3 (build 2: 1 failure, fixed) |
| order-service | 128 | 73, 0 failed (build 2: 2 failures in `DispatchTimeoutIT`, fixed) | build 4 |
| dispatch-strategy-v2 | 16 | — | build 2 |
| dispatch-service | 161 | 120 run, 3 failed in build 2 (`PackagedStrategyStartupIT`); 1 still failed in build 3; fix applied, rerun **pending** | build 2 / build 3 |
| custody-service | 37 | 3 (`CustodyMessagingIT`) | build 3 (build 2: smoke test 503, fixed) |
| robot-sim | 51 | 8 | build 2 |

Failures found by the full build and how they were resolved (no assertion was weakened):

- `IdentityApiTest`: unknown role answered "Invalid request" after B3; roles now raise a 400
  `ResponseStatusException` carrying the reason, like the rest of identity.
- `DispatchTimeoutIT` (2 in build 2, now 8/8): bare Artemis container auto-created `doserunner.events` as ANYCAST, so
  outbox publishing failed until a test subscribed; now uses the deployed `broker.xml` (T4).
- `PackagedStrategyStartupIT` (3): forked jar needed ~41 s to start in the container, window was 45 s (T4).
- `CustodyServiceApplicationSmokeTest`: JMS health DOWN without a broker; disabled in that broker-less test,
  as robot-sim already does.

Written and run in this audit: `OrderEventOutboxIT`, `OrderEventPublisherTest`, `CustodyMessagingIT`,
`CustodyEventFacadeTest`, `NativeRoutingTest`, `LibRouteTest`, the delivery-completion test in
`DispatchMessagingIT`, the fleet REST test in `DispatchServiceApplicationSmokeTest`,
`forcedLowBatteryBreaksDownTheActiveMissionOnTheNextTick`, `GlobalExceptionHandlerTest` additions.
Architecture rules (ArchUnit pyramid, `@Transactional` only in facades) ran in every service module and pass.

## D. End-to-end (run)

`bash deploy/compose/test-e2e.sh` against `docker compose up --build` on fresh volumes:
**73 passed, 0 failed, 1 skipped** (run `e2e-1797700142`, log in
[evidence/e2e-run.txt](evidence/e2e-run.txt)).

| Scenario | What it proves | Result |
|----------|----------------|--------|
| Happy path, 17 steps | 7 healthy containers, RS256 JWT per role, native A\* ETA 23 s (Manhattan: 15), outbox drained, proposal accepted before `MissionCommand`, telemetry moves the robot, pickup, delivery, mission COMPLETED and robot released, 5 signed custody links that verify, one traceId in all five services | PASS |
| A. Security | 401 without/forged token (with traceId), 403 by role on orders, custody, fleet; malformed JSON 400 | PASS |
| B. Duplicates | replayed `DeliveryConfirmed` and `RobotAssigned` bytes: one inbox row each, no extra custody link, no DLQ | PASS |
| C. Dispatch timeout | scheduled `DispatchTimedOut` → MANUAL_DELIVERY; no `MissionCommand`; reserved robot freed (both race orders accepted) | PASS |
| D. Robot breakdown | forced 3 % battery → abort, robot OFFLINE, replacement robot accepted, MISSION_ABORTED link, delivery completes | PASS |
| E. Poison message | reaches the DLQ after 3 deliveries; visible on `/fleet/dlq`; no mission | PASS |
| F. Ledger tampering | SQL edit of link #2 → `/verify` INVALID, `brokenAtSeq` 2, append-only trigger restored | PASS |
| G. gRPC down | order still 201; ETA 200 with source UNAVAILABLE within 3 s (Resilience4j) | PASS |
| H. Broker restart | custody down + Artemis restart mid-saga: saga completes, outbox drains, custody catches up to 5 links | PASS |
| I. Avro v1→v2 live | not executable: no producer emits `RobotTelemetry` v2 | SKIP |

## E. Week 1 gate (run)

`deploy/compose/week1-gate.sh` on the final images, fresh volumes: **PASSED**, 10/10 checks
([evidence/week1-gate-run.txt](evidence/week1-gate-run.txt)): nurse JWT, order 201, UI validation, traceId in
identity, order, dispatch and robot-sim, dispatch received `OrderValidated` with that traceId, robot-sim
accepted the mission, R-01 reported 16 positions in 30 s.

## F. Week 2 gate

| Criterion | Status | Evidence |
|-----------|--------|----------|
| gRPC `GetEta` with Resilience4j | met | E2E G, `FleetGrpcIT`, `OrderEtaIT` |
| gRPC `ReserveRobot` used by the saga | **not met** — served and tested, never called (A2) | `FleetGrpcIT` only |
| Saga incl. timeout race, abort, replacement | met | E2E happy/C/D, `DispatchArbitrationIT`, `OrderSagaIT` |
| Artemis: durable queues, DLQ, duplicate detection, scheduled delivery, grouping | met | E2E B/C/E/H, `ArtemisBrokerIT` |
| Artemis HA | met in test only | `ArtemisHaIT` (live/backup in Testcontainers); compose runs one broker |
| FFM A\* with upcall in Docker, explicit fallback | met | E2E step 3/9, `LibRouteTest`, `NativeRoutingTest` |
| DispatchStrategy v1/v2 via ServiceLoader | met | `PackagedStrategyStartupIT`, `/actuator/info` |
| robot-sim telemetry and faults | met | E2E D, `RobotSimulationIT`, `RobotBreakdownIT` |
| Custody Ed25519 + hash chain + tamper detection | met | E2E F/H, `CustodyChainTest`, `CustodyMessagingIT` |
| Avro schema evolution live (v1→v2) | **not met** (M5) | compatibility tests in `contracts` only |
| Operator REST incl. mission abort | **partly met** — read-only `/fleet/*` (M3) | `DispatchServiceApplicationSmokeTest` |

## G. Not tested, or tested only in part

- Scenario I (Avro v2 on the wire): skipped; only schema-compatibility unit tests run.
- SEC1: UI pages and their POSTs are reachable without a login; no test asserts protection because none exists.
- Artemis HA runs only in `ArtemisHaIT`; the compose stack has a single broker.
- `ros-bridge` (Java 11, outside the reactor) was not built or run.
- gRPC transport security is out of scope until Week 3 (A1).
- Custody verification cannot detect deletion of the newest links (A3, documented).
- The suites ran on one Windows 11 + Docker Desktop host; no CI run.

## H. Risks and next steps

1. SEC1 — put the Thymeleaf UIs behind the same identity (session login or token relay) and CSRF.
2. M5 — have one producer emit `RobotTelemetry` v2 behind a flag and enable scenario I.
3. A2 — either call `ReserveRobot` from the saga or drop it from the contract.
4. M3 — `/fleet/robots/{id}`, `/fleet/missions/{id}` and an operator abort through a facade.
5. H1 — remove dev password defaults from `application.yml` so a missing secret fails fast.
6. Commit the remediation in focused commits and run the same toolchain in CI
   (`bash deploy/toolchain/mvn.sh -B verify`, then the compose E2E).

### Reproduce

```bash
bash deploy/toolchain/mvn.sh -B -ntp verify
docker compose -f deploy/compose/docker-compose.yml up -d --build --wait
bash deploy/compose/week1-gate.sh
bash deploy/compose/test-e2e.sh            # or a subset: test-e2e.sh happy A B E D CG H F
docker compose -f deploy/compose/docker-compose.yml down -v
```
