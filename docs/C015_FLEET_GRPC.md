# C015 — Avro FleetService server

The approved server binds the frozen `doserunner.FleetService` unary descriptors
and Avro single-object marshaller. No Protobuf or contract changes are involved.
Presentation delegates to transactional `DispatchFacade`; `ReservationStore`
uses the fleet database. Dispatch Flyway V3 adds `fleet_reservations`. This is a
separate migration history from C014's order-service V3; coordinate any unpublished
fleet migrations before deployment. Never rewrite an applied migration.

## Approved behavior

GetEta is strictly read-only, including when holds expire. It uses a repeatable-read
snapshot, the existing strategy (IDLE, battery >=20, nearest pharmacy, ID tie break)
and the injected RoutePlanner. ETA remains pharmacy-to-destination at one second
per Manhattan movement, excluding robot-to-pharmacy travel. C016 can replace the
planner later. An unavailable reply has null robot/ETA. This is an estimate,
not a guarantee of capacity when another request arrives.

ReserveRobot creates only a durable hold. It never creates a mission, marks a robot
BUSY or stages/publishes messages. All reservation and assignment writers lock
all robot rows in ID order and refresh them before inspecting history/holds.
Active holds exclude their robot from competing selection. Robot status remains
IDLE until assignment, so the existing fleet board does not display reservations.
The approved small-fleet serialization limit and prohibition on concurrent fleet
provisioning/deletion remain.

The first successful request stores its full Avro request, destination, controlled
flag, robot, ETA and absolute expiry. Positive holdSeconds defaults to the frozen
120. Identical retries return the stored result without extending expiry;
conflicting requests fail. No-capacity requests store nothing and may retry.
Expired requests return reserved=false, never silently renew. Hold rows are retained.
A hold is active only when expires_at > now; equality is expired. Expired rows do
not block selection and require no cleanup. Clock values use PostgreSQL microsecond
precision; instances must have synchronized clocks.

Existing ASSIGNED history returns that assignment without creating a new hold;
terminal-only history rejects implicit reassignment. When assignment predates any
hold, its reply ETA is calculated for the supplied destination: legacy mission
rows do not store the original reservation request. A gRPC response does not
validate that the order exists or is pharmacist-approved; order-service owns that.

C005 consumes an unexpired own hold only after validating exact destination
(including ward/room) and controlled flag. It rechecks robot eligibility. Ineligible
held robots cause the existing C005 rollback/retry/DLQ path until expiry. After
expiry normal selection applies, while conflicting validation remains rejected.
The low-level assignment method cannot bypass destination validation on an active
own hold. Consuming a hold, mission/BUSY update, inbox receipt and immutable outbox
pair commit or roll back together. Existing C005 event hashing, sequence allocation
and publication recovery are preserved. ReserveRobot does not acquire the outbox
coordination lock, so it never reverses C005's coordination-row → fleet lock order.

C014 scheduling remains independent: reservation expiry does not cancel or reschedule
DispatchTimedOut, and does not implement an order-state transition.

## Runtime and errors

- DISPATCH_GRPC_ENABLED defaults true; false disables the listener.
- DISPATCH_GRPC_ADDRESS defaults 127.0.0.1; DISPATCH_GRPC_PORT defaults 9090.
  Compose sets DISPATCH_GRPC_ADDRESS=0.0.0.0 and configures Chbel's order client
  with DOSERUNNER_ORDER_FLEET_HOST=dispatch-service, using internal port 9090.
  No host port publication is required. Port 0 is useful for isolated tests.
- Spring starts the server and fails startup on a bind error. Shutdown allows five
  seconds for calls to finish before forcing termination.
- Invalid fields: INVALID_ARGUMENT. Conflicting requests/terminal history:
  FAILED_PRECONDITION. Capacity exhaustion: normal negative Avro reply with reason.
  Transient database/connection failure: UNAVAILABLE. Other failures: INTERNAL,
  with server-side details logged rather than returned to callers.
- Malformed Avro follows the unchanged shared marshaller's INTERNAL mapping.

**Networking limitation:** this listener uses plaintext and has no gRPC caller
identity enforcement. REST JWT filters do not protect it. Use only trusted
networks; binding beyond loopback requires deployment access control. Chbel's
client, Resilience4j and shared transport security are not implemented here.

**Eligibility limitation:** controlled is checked for reservation/validation
consistency but does not introduce controlled-medication compartment eligibility.
Existing synthetic C1 mappings are not safety enforcement.

## Verification and integration boundary

FleetGrpcIT uses real TCP gRPC/Avro and isolated PostgreSQL for read-only ETA,
immutable retry/expiry, conflicts, concurrency, rollback, restart-context recovery,
mission history and assignment races. DispatchMessagingIT additionally races a
real gRPC reservation with real Artemis OrderValidated delivery and checks the
existing outbox. FleetGrpcServiceTest exercises transport error mapping. Existing
C003/C005 and architecture checks remain regression coverage.

Application-context recreation proves durable hold recovery; no host power-loss
or database/broker failover claim is made. Separate C005 DB/JMS commits and finite
broker duplicate-cache limitations remain unchanged. A lost RPC response can be
retried with the same order/request. No reservation renewal API is added.

Joint I4 remains pending until Chbel's actual client is tested. Local transport
interoperability does not establish joint integration or hosted CI success.

Final local Java 25 verification: focused 52 tests (28 unit/architecture + 24
integration), full reactor 405 tests (326 Surefire + 79 Failsafe), all zero
failures/errors/skips. All 11 reactor entries passed; full counts reconcile
with 61 XML suites. Exact commands and local log paths are recorded in progress.md.
Server implementation complete, independently APPROVED with zero findings and
manually verified (20 checks plus outgoing Avro assertions). Joint I4 remains
pending; C015 stays in_progress. See [the reproducible manual smoke test](C015_SMOKE_TEST.md).


## Publication staging (prepared, not executed)

From the repository root, inspect the existing index first. Stage exactly these
18 C015 implementation/test/configuration/documentation files. Keep local feature
trackers, progress/handoff, agent/Repowise/Obsidian/editor configuration and all
/tmp smoke artifacts unstaged, consistent with C014 publication. This list does
not authorize committing or pushing.

```sh
rtk git diff --cached --name-only
rtk git add -- \
  dispatch-service/README.md \
  dispatch-service/pom.xml \
  dispatch-service/src/main/java/tn/rnu/eniso/doserunner/dispatch/config/DispatchConfiguration.java \
  dispatch-service/src/main/java/tn/rnu/eniso/doserunner/dispatch/facade/DispatchFacade.java \
  dispatch-service/src/main/java/tn/rnu/eniso/doserunner/dispatch/facade/OrderValidatedFacade.java \
  dispatch-service/src/main/resources/application.yml \
  dispatch-service/src/test/java/tn/rnu/eniso/doserunner/dispatch/DispatchFacadeTest.java \
  dispatch-service/src/test/java/tn/rnu/eniso/doserunner/dispatch/DispatchMessagingIT.java \
  dispatch-service/src/test/java/tn/rnu/eniso/doserunner/dispatch/FleetPersistenceTest.java \
  dispatch-service/src/main/java/tn/rnu/eniso/doserunner/dispatch/config/FleetGrpcServer.java \
  dispatch-service/src/main/java/tn/rnu/eniso/doserunner/dispatch/dao/ReservationStore.java \
  dispatch-service/src/main/java/tn/rnu/eniso/doserunner/dispatch/pres/FleetGrpcService.java \
  dispatch-service/src/main/resources/db/migration/V3__fleet_reservations.sql \
  dispatch-service/src/test/java/tn/rnu/eniso/doserunner/dispatch/FleetGrpcIT.java \
  dispatch-service/src/test/java/tn/rnu/eniso/doserunner/dispatch/FleetGrpcServiceTest.java \
  dispatch-service/src/test/resources/application.properties \
  docs/C015_FLEET_GRPC.md \
  docs/C015_SMOKE_TEST.md
rtk git diff --cached --check
rtk git diff --cached --stat
rtk git diff --cached --name-status
```
