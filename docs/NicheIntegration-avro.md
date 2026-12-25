# Niche integration — Apache Avro (owner: Chbel)

Status: **week 1 done, I2 and I3 proven (§9); week 2 saga, compensation, I4 and schema evolution done (§10)**. Avro is the single contract language of DoseRunner, for async messages on
Artemis and for sync gRPC calls between order-service and dispatch-service.

## 1. Why Avro (the problem it solves)

DoseRunner has two kinds of consumers that cannot be redeployed together:

- **Services** (order, dispatch, custody) released by four different people.
- **Robots** whose firmware is updated one by one. A v1 and a v2 robot run on the same floor at the same time.

Java serialization breaks as soon as a class changes, so it can't handle this. JSON has no enforced schema,
and it lets a producer silently drop a field that a consumer still needs. Avro gives us:

| Need | Avro feature |
|---|---|
| One contract shared by 4 services and the robots | `.avsc` schemas in `contracts/`, Java classes generated at build time |
| A consumer can read a newer or older producer | Schema resolution (writer schema vs reader schema, defaults for added fields) |
| Know *which* version wrote a message, without a registry server | **Single-object encoding**: 2-byte marker + CRC-64-AVRO fingerprint of the writer schema |
| The same language for sync calls | gRPC is format-agnostic: `MethodDescriptor.Marshaller<T>` backed by Avro |
| Compact messages for robots | Binary encoding, no field names on the wire |

If you remove Avro, robot firmware v1/v2 can no longer coexist and every schema change becomes a
coordinated big-bang deployment.

## 2. What was built

### 2.1 `contracts` module (shared by everybody)

| Class | Role |
|---|---|
| `ContractCatalog` | The list of every generated contract class (events, robot, gRPC). |
| `messaging.AvroMessageCodec` | Single-object encode/decode. `encode(record) → byte[]`, `decode(bytes, Type.class)`, `decode(bytes)` (type found from the fingerprint), `registerWriterSchema(schema)` for v1/v2 coexistence. Calls `AvroTrust.install()`. |
| `messaging.AvroJmsMessages` | JMS adapter: `toMessage(session, record)` builds a `BytesMessage` and sets `eventType`. `fromMessage(message[, Type.class])` reads it back. |
| `grpc.AvroMarshaller<T>` | `io.grpc.MethodDescriptor.Marshaller<T>` on top of the codec. Decode failures become `Status.INTERNAL`. |
| `grpc.FleetServiceDescriptors` | `GET_ETA` (unary, safe), `RESERVE_ROBOT` (unary, idempotent) and the `ServiceDescriptor` for `doserunner.FleetService`. Dispatch binds them on the server, order uses them on the client. No `.proto`, no protoc. |
| `AvroCodecException` | Every codec failure (bad marker, unknown fingerprint, truncated payload, wrong type). |

`jakarta.jms-api` is an *optional* dependency of `contracts`: services that publish already get it from
`spring-boot-starter-artemis`, and the codec itself does not need it.

### 2.2 How a service uses it

Publishing (what order-service does):

```java
jmsTemplate.send(Addresses.EVENTS, session -> {
    BytesMessage message = avroJmsMessages.toMessage(session, orderValidated);
    message.setStringProperty(MessageHeaders.ORDER_ID, orderId);
    message.setStringProperty(MessageHeaders.TRACE_ID, MDC.get("traceId"));
    return message;
});
```

Consuming (what dispatch-service's `OrderValidatedListener` does for I3):

```java
@JmsListener(destination = "doserunner.events::dispatch-service", selector = "eventType = 'OrderValidated'")
void on(Message message) throws JMSException {
    OrderValidated event = avroJmsMessages.fromMessage(message, OrderValidated.class);
}
```

gRPC (week 2, I4):

```java
EtaReply reply = ClientCalls.blockingUnaryCall(channel, FleetServiceDescriptors.GET_ETA, callOptions, request);
ServerServiceDefinition.builder(FleetServiceDescriptors.SERVICE)
        .addMethod(FleetServiceDescriptors.GET_ETA, ServerCalls.asyncUnaryCall(this::getEta));
```

### 2.3 order-service (the business side)

| Layer | Content |
|---|---|
| `pres` | REST `/orders`, `/pharmacy/*`, `/formulary/*`, Thymeleaf `/ui/orders/new`, `/ui/orders/{id}`, `/ui/pharmacy/queue`, `CurrentActor` |
| `facade` | `OrderFacade.place()` reserves stock and saves the order in **one transaction**. Also `validate()`, `reject()` (releases stock), and `FormularyFacade` (`@Cacheable("formulary")`, evicted on update) |
| `bo` | `OrderBO` (state machine, controlled-substance cap of 10 units), `StockBO` (reserve/release), `FormularyBO` |
| `dao` | JPA entities + repositories; the stock row is read with `PESSIMISTIC_WRITE` so concurrent orders never oversell |
| `messaging` | `OrderEventPublisher`: maps to `OrderPlaced` / `OrderValidated` and sends **after commit** |
| `shared` | `OrderStatus` + domain exceptions (transversal, used by every layer, depends on none) |

Flyway: `V1__init.sql` (drug, stock_item, ward, medication_order) and `V2__seed_formulary.sql` (22 drugs, 7 of them
controlled; 8 wards with their grid cell, and `PHARMACY` is not a delivery destination).

## 3. Wire format

```
+------+------+----------------------------+-------------------------------+
| 0xC3 | 0x01 | CRC-64-AVRO fingerprint     | Avro binary body              |
|      |      | (8 bytes, little endian)   | (writer schema)               |
+------+------+----------------------------+-------------------------------+
```

- JMS: always a `BytesMessage`, with the properties `eventType`, `orderId`, `traceId` (+ `robotId`/`JMSXGroupID` on
  `robot.commands`).
- gRPC: the same bytes are the HTTP/2 message payload. A server can tell exactly which schema version a client used.
- `AvroMessageCodec.encode` produces **byte-for-byte** the same output as the generated `toByteBuffer()`
  (test `encodedBytesAreIdenticalToTheGeneratedClassEncoding`).

## 4. Schema evolution (v1 → v2)

Rules agreed for every contract (ADR 0001):

1. Only add fields **with a default** (`["null", T]` + `default: null`, or an enum with a `default` symbol).
2. Never rename or remove a field without a default; never change a type.
3. A reader that sees a writer it doesn't know fails loudly (`AvroCodecException`) and never misreads.

How the codec handles two versions at once: the decoder resolves the writer schema from the fingerprint through a
`SchemaStore`. A consumer compiled against v1 reads v2 bytes after `registerWriterSchema(v2)`. The test
`readerOnCurrentSchemaReadsBytesFromANewerRegisteredWriterSchema` writes a RobotTelemetry that has an extra
`temperatureC` field and reads it back as the current `RobotTelemetry` class.

Week 2: the v1 → v2 evolution of `RobotTelemetry` (`status` enum with default `UNKNOWN`, nullable `temperatureC`) is
proven in `RobotTelemetryEvolutionTest`: v1 writer + v2 reader, v2 writer + v1 reader, and a v3 that adds a field
without a default is rejected by `SchemaCompatibility`. The CI job `avro-compat` compares every `.avsc` of a PR with
the one on `develop` and fails when a schema is not backward compatible (§10).

## 5. Delivery guarantees and their limits

- An event is published **only after the database commit** (`TransactionSynchronization.afterCommit`). An order
  that was rolled back is never announced (`neverSendsWhenTheTransactionRollsBack`, `aRejectedPlacementPublishesNothing`).
- Messages are persistent (`deliveryPersistent=true`) and go to the multicast address `doserunner.events`.
- **Known gap:** if the service crashes between the commit and the send, the event is lost and the failure is only
  logged (ERROR with the orderId). The fix is a transactional outbox. It is an open point for week 2.
- Every event carries a fresh `eventId` (UUID). Consumers deduplicate on it, because delivery is at-least-once.

## 6. Tests

| Level | Test | What it proves |
|---|---|---|
| Unit | `AvroMessageCodecTest` (11) | round-trip of every message, fingerprint header, wrong type / unknown fingerprint / bad marker / truncated payload rejected, v2 writer read by a v1 reader |
| Unit | `AvroJmsMessagesTest` (3) | `BytesMessage` body + `eventType`, non-bytes messages rejected |
| Unit | `AvroMarshallerTest` (5) | round-trip of the 4 gRPC records, defaults/nulls, garbage → `INTERNAL` |
| Integration | `FleetServiceDescriptorsTest` (3) | **real in-process gRPC server and channel** carrying Avro bodies for GetEta and ReserveRobot |
| Unit | `StockBOTest`, `OrderBOTest`, `FormularyBOTest`, `OrderFacadeTest` (mocked repositories), `OrderEventPublisherTest`, `CurrentActorTest` | business rules, after-commit publishing, actor resolution |
| Testcontainers | `OrderPlacementIT` (Postgres + Artemis) | stock and order committed together; 409 with no change when stock is short; **rollback of the reservation** when the insert fails; 8 concurrent orders on 5 units → exactly 5 placed |
| Testcontainers | `FormularyCacheIT` | the second call issues **zero SQL statements** (Hibernate statistics); an update evicts both the item and the list |
| Testcontainers | `OrderEventPublishingIT` | a real topic subscriber on Artemis receives `OrderPlaced` then `OrderValidated`, decodes them, and finds the request's `traceId` in the headers |
| Testcontainers (I3) | `OrderToDispatchContractIT` | on the broker booted with the real `deploy/artemis/broker.xml`, the `doserunner.events::dispatch-service` queue receives **exactly one** `OrderValidated` and no `OrderPlaced` (the queue filter works); `eventType`, `traceId`, `orderId` properties set; the body has the OrderValidated fingerprint and decodes to the same orderId; canonical UUIDs, `pharmacistId` = JWT `sub`, destination grid point present |
| Testcontainers (I2) | `OrderSecurityIT` | no token → 401, wrong role → 403, both as `ApiError` JSON with the traceId; NURSE on `POST /orders` → 201; PHARMACIST only on `/pharmacy/**` and formulary edits; a spoofed `X-User-Id` never overrides the token `sub` |
| Testcontainers (I2) | `OrderRateLimitIT` | over its bucket a caller gets 429 + `Retry-After` + `ApiError` with traceId; buckets are per token subject; `/actuator/health` is never limited |
| Testcontainers | `UiPagesIT` | Thymeleaf pages render; nurse → pharmacist flow through the forms |
| Architecture | `PyramidArchitectureTest` (ArchUnit) | pres → facade → bo → dao, only facade uses `messaging`, bo has no Web/JPA/JMS, `@Transactional` only in facade |

Every Testcontainers test boots Artemis with the real `deploy/artemis/broker.xml` (path passed by Maven as the
`broker.configuration` system property), so the tests use the same addresses, queue filters, DLQ and redelivery
settings as compose and Kubernetes.

Run them with `./mvnw -B -pl contracts,order-service -am verify` (Docker must be running).

## 7. How to try it

```bash
sh deploy/compose/gen-jwt-key.sh
docker compose -f deploy/compose/docker-compose.yml up -d --build --wait

login() { curl -s -X POST localhost:8081/auth/login -H 'Content-Type: application/json' \
          -d "{\"username\":\"$1\",\"password\":\"DoseRunner-2026\"}" | sed -E 's/.*"accessToken":"([^"]+)".*/\1/'; }
NURSE=$(login nurse); PHARMA=$(login pharmacist)

curl -s -X POST localhost:8082/orders -H "Authorization: Bearer $NURSE" -H 'Content-Type: application/json' \
     -H 'x-request-id: try-1' \
     -d '{"patientRef":"P-0042","drugCode":"MORPH-10","qty":2,"ward":"CARDIO-2","room":"214"}'
curl -s localhost:8082/pharmacy/queue -H "Authorization: Bearer $PHARMA"
curl -s -X POST localhost:8082/pharmacy/orders/<id>/validate -H "Authorization: Bearer $PHARMA" -H 'x-request-id: try-1'
docker compose -f deploy/compose/docker-compose.yml logs dispatch-service | grep try-1
```

Without a token the REST API answers 401, and with the wrong role 403, both as `ApiError` JSON.

UI: http://localhost:8082/ui/orders/new and http://localhost:8082/ui/pharmacy/queue. In the Artemis console
(http://localhost:8161), the address `doserunner.events` shows the messages, with `eventType`/`traceId` as properties.

## 8. Decisions and fallback

- **Avro for gRPC: kept.** The marshaller works over a real gRPC channel in the tests, so the week-1 Protobuf
  fallback (blueprint §12) is not needed. To be confirmed in `docs/retro-w1.md`.
- **No schema registry**: the fingerprint plus a local `SchemaStore` is enough for the v1/v2 demo, and it means
  one less moving part in the cluster.
- **Who is the user (I2)**: on the REST API the actor is always the JWT `sub`. `CurrentActor` only falls back to
  the `X-User-Id` dev header and then a demo id on the public `/ui/**` pages, which have no login yet (team
  decision pending with identity-service).
- **Security is shared, not copied**: order-service has no security class of its own. It uses `commons/sec`
  (roles claim → `ROLE_*`, `ApiError` 401/403 with traceId, per-user `RateLimitFilter`).

## 9. Integrations I2 and I3 (results)

| Step | Proof in the tests | Proof on the running stack (docker-compose) |
|---|---|---|
| **I2**: identity's JWT accepted by order-service | `OrderSecurityIT`, `OrderRateLimitIT` | Login as `nurse` → `POST /orders` 201; no token → 401; nurse on `/pharmacy/orders/{id}/validate` → 403; pharmacist → 200 `VALIDATED` |
| **I3**: Avro `OrderValidated` from order consumed by dispatch | `OrderToDispatchContractIT` (real `broker.xml`) | `deploy/compose/week1-gate.sh`: dispatch logs `Received OrderValidated … for order …` with the request's traceId, the robot accepts the mission and moves |

Week 1 gate run on compose: **PASSED** (login → order → validation → Avro event on Artemis → dispatch →
robot-sim moves, one traceId in the logs of identity, order, dispatch and robot-sim).

Known issue in the gate script (owner: deploy): `week1-gate.sh` builds `docker compose -f $HERE/...` without
quotes, so on a clone whose path contains a space every `logs` check reports FAIL even when the flow works.
Quoting the compose file path fixes it.

## 10. Week 2: order saga, compensation, I4 and the schema gate

### 10.1 Saga in order-service
order-service listens on `doserunner.events::order-service` (`SagaEventListener` → `SagaFacade` → `SagaBO`) and moves
the order through the states agreed on day 8:
`PLACED → VALIDATED → ASSIGNED → PICKED_UP → DELIVERED`, plus `MANUAL_DELIVERY` and `CANCELLED`
(`V4__saga_state.sql` migrates old `COMPLETED` / `REJECTED` rows).

| Event | Effect |
|---|---|
| `RobotAssigned` | `VALIDATED → ASSIGNED`, stores robot, mission and ETA. The same mission again is ignored, another mission is rejected |
| `PickupConfirmed` | `ASSIGNED → PICKED_UP` for the assigned robot only; the reserved stock is consumed |
| `DeliveryConfirmed` | `PICKED_UP → DELIVERED`, stores the receiving nurse |
| `MissionAborted` | before pickup: back to `VALIDATED` (or `MANUAL_DELIVERY` + stock released once the dispatch deadline passed); after pickup: `MANUAL_DELIVERY` |
| `DispatchTimedOut` | **compensation**: an order still `VALIDATED` goes to `MANUAL_DELIVERY` and its stock is released; ignored once the order moved on |

- **Idempotence:** table `processed_event(event_id PK)`. The `eventId` is inserted in the same transaction as the
  state change, so a redelivered event is a `DUPLICATE` and changes nothing.
- **Out of order:** an event that arrives too early (for example `PickupConfirmed` before `RobotAssigned`) throws
  `SagaEventNotApplicableYetException`; the transaction rolls back and Artemis redelivers it (1 s × 2, max 3), so it
  is applied once the earlier event is in. An event that can never apply (unknown order, bad UUID, wrong robot) ends
  in the DLQ.
- The REST handovers `POST /pharmacy/orders/{id}/pickup` and `POST /orders/{id}/delivery` apply the same rules and
  publish `PickupConfirmed` / `DeliveryConfirmed`. Their own `eventId` is recorded first, so the echo that comes back
  from the broker is a duplicate.

### 10.2 I4: ETA over gRPC with a circuit breaker
`GET /orders/{id}/eta` calls dispatch's `FleetService/GetEta` (Avro over gRPC) through Resilience4j: a deadline
(1 s), a `Retry` (2 attempts, transient codes only) and a `CircuitBreaker` named `dispatch`. When dispatch is down or
the breaker is open, the answer is the fallback **"ETA unknown, order queued"**, and `/actuator/circuitbreakers`
shows the state (`OPEN`, failure rate, not-permitted calls).

Resilience4j is wired programmatically (registry + decorators) instead of `@CircuitBreaker` annotations. The only
Spring starter in the 2.4.0 BOM is `resilience4j-spring-boot3`; it references
`org.springframework.boot.actuate.health.HealthIndicator` and `HealthContributorAutoConfiguration`, which no longer
exist in Spring Boot 4.1, so the starter does not load. The behaviour (breaker + fallback + retry + timeout) is the
same as the blueprint asks.

### 10.3 Tests
| Test | What it proves |
|---|---|
| `SagaBOTest` (21) | every transition, the ignored / rejected / retried-later cases, the compensation |
| `OrderSagaIT` (7, Postgres + Artemis, dispatch stubbed by sending its events) | happy path, duplicates, timeout compensation, timeout after assignment ignored, abort before / after pickup, out-of-order pickup applied on redelivery, unknown order in the DLQ |
| `OrderHandoverIT` (3) | pickup / delivery REST, roles, 409 out of order, published events and their traceId |
| `FleetEtaClientTest` (7, in-process gRPC) | deadline, retry on transient codes only, breaker opens and refuses calls |
| `OrderEtaIT` (3) | dispatch unreachable → fallback message and breaker `OPEN` on `/actuator/circuitbreakers` |
| `RobotTelemetryEvolutionTest` (6), `SchemaCompatibilityGateTest` (6) | v1 / v2 both ways, breaking v3 rejected, the CI gate |

### 10.4 Points settled with the merge of `artemis/week2` (825dc94)
- Telemetry: every producer and test now uses the `RobotTelemetry` builder; production stays **v1** on purpose
  (v2 is proven by `RobotTelemetryEvolutionTest`, promoting it is a separate decision).
- Compose: `DISPATCH_GRPC_ADDRESS=0.0.0.0` on dispatch and `DOSERUNNER_ORDER_FLEET_HOST=dispatch-service` on
  order-service are in `docker-compose.yml`, so I4 works on the stack.
- A robot selected after the timeout no longer moves: dispatch waits for the order-service decision (§10.5).

### 10.5 Initial-dispatch arbitration (`DispatchDecision`, agreed with dispatch on PR #17)
order-service is the authority on who wins between the first robot assignment and the dispatch timeout. Dispatch
publishes `RobotAssigned` only, and sends `MissionCommand` only after a matching `ACCEPTED` decision.

New event `contracts/src/main/avro/events/DispatchDecision.avsc` (producer order-service, on `doserunner.events`,
fingerprint `c8299b441b70ea97`, pinned by `DispatchDecisionContractTest`): `eventId`, `occurredAt`, `orderId`,
`causationEventId`, `outcome` (`UNKNOWN` default / `ACCEPTED` / `TIMED_OUT` / `REJECTED`), nullable `missionId`,
`robotId`, `reason`.

Rule: **the first eligible order-service transaction that commits wins**. The order row is locked
(`findForUpdate`, then inbox, then stock), and state, stock, inbox, winner (`dispatch_race`) and the decision
(`dispatch_decision_outbox`) commit together (`V5__dispatch_arbitration.sql`).

| Situation | Result |
|---|---|
| `RobotAssigned` on a `VALIDATED` order, no winner | `ASSIGNED`, winner ACCEPTED, `ACCEPTED` reply |
| Scheduled timeout on a `VALIDATED` order, no winner | `MANUAL_DELIVERY`, stock released once, winner TIMED_OUT, `TIMED_OUT` reply (mission/robot null) |
| Assignment after the timeout won | state and stock kept, `REJECTED` / `DISPATCH_TIMEOUT` for that candidate |
| Timeout after the acceptance won | no-op, no reply |
| Another candidate after the acceptance | `REJECTED` / `OTHER_ASSIGNMENT_ACCEPTED` |
| The accepted mission again under a new `eventId`, identical content | the original `ACCEPTED` is published again, also after pickup |
| The accepted mission again under a new `eventId`, other robot, ETA, path or `occurredAt` | refused (DLQ), acceptance, winner and stock unchanged |
| Assignment before validation | retried by redelivery |
| Same `eventId` with another payload | refused (DLQ), nothing changes |
| A timeout that is not the scheduled one (other id or deadline) | refused (DLQ) |
| `eventType` / `orderId` headers missing or not matching the Avro body | refused by the listener before any write (DLQ) |
| `missionId` that is not a canonical UUID | refused (DLQ) |

Two fingerprints are kept for an accepted assignment (`V6__accepted_assignment_identity.sql`): the full payload hash
(inbox identity, contains the `eventId`) and a **semantic** hash of the same record with only `eventId` blanked. A
replay of the accepted mission under a new `eventId` reuses the acceptance only if its semantic hash is identical;
otherwise it fails closed. A winner recorded before V6 has no semantic hash, so a fresh replay of it cannot be proven
equivalent and is refused.

Replies are published by `DispatchDecisionRelay` from the outbox with the broker duplicate id
`order:dispatch-decision:<eventId>`; the JMS send commits before the row is marked sent, so a lost marker resends the
same bytes and the broker drops the copy. Tests: `DispatchArbitrationBOTest` (13), `SagaEventListenerTest` (15),
`DispatchArbitrationIT` (10: acceptance first, timeout first, other candidate and equivalent replay after pickup,
conflicting fresh replays, duplicates and tampered payload, forged timeout, header/body mismatches through the broker
to the DLQ, rollback of everything on a failed write, broker failure and lost sent marker, assignment and timeout
racing on **two application instances** with exactly one winner per order).

### 10.6 Replacement after a breakdown (C021, order side)
Policy proposed with dispatch, pending dispatch's implementation: the initial assignment plus **at most two
replacements**, before pickup only. `V7__dispatch_replacement_attempts.sql` keys the winner (`dispatch_race`) and the
timeout (`dispatch_timeout_outbox`) by `(order, attempt)`; attempt 0 is the initial dispatch. No schema change.

| Event | Result |
|---|---|
| `MissionAborted` of the current mission before pickup, reason `ROBOT_FAULT` / `LOW_BATTERY` / `PATH_BLOCKED`, attempts left | order back to `VALIDATED`, stock kept, attempt marked aborted, next attempt opened with its own `DispatchTimedOut` 120 s later |
| same with `OPERATOR_CANCEL` / `UNKNOWN`, or the third accepted mission aborted | `MANUAL_DELIVERY`, stock released once |
| `MissionAborted` after pickup | `MANUAL_DELIVERY`, consumed stock kept |
| `MissionAborted` of an already aborted mission, or an exact duplicate | ignored |
| `MissionAborted` naming another robot for the current mission, or headers not matching the body | refused (DLQ) |
| `RobotAssigned` in the open attempt | first committed candidate `ACCEPTED`, others `REJECTED` / `OTHER_ASSIGNMENT_ACCEPTED` |
| `RobotAssigned` reusing an aborted mission under a new eventId | refused (DLQ); an exact duplicate still re-sends its original decision |
| `RobotAssigned` after the limit | `REJECTED` / `REPLACEMENT_LIMIT_REACHED` |
| `DispatchTimedOut` of a superseded attempt | ignored |
| `DispatchTimedOut` of the open attempt before any acceptance | `MANUAL_DELIVERY`, stock released once, `TIMED_OUT` reply |

Tests: `DispatchArbitrationBOTest` (27), `SagaEventListenerTest` (16), `DispatchArbitrationIT` (14: two
replacements then exhaustion, replacement timeout, operator cancel, replacement candidates and the replacement timeout
racing on two application instances with one winner per attempt).

## 11. Week 3: size, demo of the gate, the breaker under Istio, metrics

### 11.1 Size: Avro against JSON (measured)
`RobotTelemetrySizeTest` encodes one telemetry `R-01 (12,7) 85 %` both ways and asserts the byte counts:

| Encoding | Bytes |
|---|---|
| JSON (`{"robotId":"R-01","x":12,"y":7,"battery":85}`) | 44 |
| Avro binary body | 9 |
| Avro single-object (what goes on Artemis: 2 magic + 8 fingerprint + body) | 19 |

The body is about 5× smaller because the names `robotId`, `x`, `y`, `battery` are in the schema, not in every
message; ints are zig-zag varints (85 → 2 bytes). The 10-byte header is the price of evolution: it names the writer
schema. For 20 robots at one telemetry per second: 22,800 B/min in Avro against 53,160 B/min in JSON (also asserted).

### 11.2 The gate going red (demo)
Branch `demo/breaking-schema` (`411e2b4`, based on PR #17, never to be merged) adds
`{"name": "floor", "type": ["null","int"]}` to `RobotTelemetry` **without a default**. Opening a PR from it into
`develop` turns `avro-compat` red with:

```
RobotTelemetry: READER_FIELD_MISSING_DEFAULT_VALUE at /fields/4 (floor)
```

`mvn verify` is red too, and for the same reason: the generated builder throws `Field floor ... has no default value`
for every producer that does not set it. Adding `"default": null` makes both green: that is the fix to show.

### 11.3 The breaker under Istio fault injection (demo moment #1, with Mouheb)
The call: `GET /orders/{id}/eta` → `FleetService/GetEta` with a **1 s deadline**, **2 attempts** (200 ms apart) and
the breaker `dispatch` (count window 10, minimum 4 calls, opens at **≥ 50 %** failures, 10 s open, 1 trial call).
The retry wraps the breaker, so **each attempt** is recorded.

Expected behaviour with the planned fault (5 s delay on 50 % of dispatch requests):

- a delayed attempt ends in `DEADLINE_EXCEEDED` after 1 s, never 5 s: the nurse waits at most about 2.2 s;
- the retry often answers, but half the attempts failed, so the breaker opens at 50 %.
  `FleetEtaClientTest.halfTheAttemptsHittingTheDeadlineOpenTheBreakerEvenThoughEachRetryAnswered` proves it
  with every other attempt slow;
- once open: fallback "ETA unknown, order queued" at once, no call to dispatch, `/actuator/circuitbreakers` shows
  `OPEN` and Grafana shows `resilience4j_circuitbreaker_state{state="open"} 1`.

With a random 50 % the failure rate wanders around the threshold, so the breaker does not open on every run. For a
demo that must pass 3 times in a row, inject the fault on **100 %** (or at least 80 %) of requests.

**Istio retries × Resilience4j retries.** If the dispatch VirtualService also retries `N` times, one nurse request can
reach dispatch `2 × (1 + N)` times (N = 2 → 6 calls). The nurse's wait stays bounded by the gRPC deadline, but the
load on a sick dispatch multiplies. Proposed cap for Mouheb's VirtualService on the gRPC port: `attempts: 1`,
`retryOn: unavailable,connect-failure,reset` (not on a timeout), `perTryTimeout: 500ms`. The application keeps its
own retry, which is the one the breaker sees.

### 11.4 Metrics for Grafana
order-service now exposes `/actuator/prometheus` (public on the pod, not routed by the gateway) with
`resilience4j_circuitbreaker_state`, `resilience4j_circuitbreaker_calls_seconds`,
`resilience4j_circuitbreaker_failure_rate` and `resilience4j_retry_calls_total`, plus the usual JVM, HTTP and
Hikari metrics. `OrderEtaIT` checks that the open state and the failed retries reach the endpoint.

### 11.5 What still needs the cluster
- dispatch-service binds its gRPC server on `0.0.0.0` in k8s since #24. order-service still needs
  `DOSERUNNER_ORDER_FLEET_HOST=dispatch-service` in `deploy/k8s/services/order-service.yaml` (set in Compose only):
  without it order-service calls `localhost:9090` in the mesh and the ETA always falls back.
- The run itself (fault injection, breaker opening, 30 s GIF) is done with Mouheb on the kind cluster.

### 11.6 Placing the same order twice (`Idempotency-Key`)
A double click, or a client retrying after a lost response, used to create two orders and reserve the stock twice.
`POST /orders` now accepts an optional `Idempotency-Key` header (1–100 characters, scoped to the nurse):

| Request | Result |
|---|---|
| first request with a key | 201, order created, stock reserved, `OrderPlaced` in the outbox |
| same nurse, same key, same order | 200 with the **same** order; no second reservation, no second event |
| same nurse, same key, different order | 409, nothing changes |
| another nurse with the same key, or no key | a new order (keys never merge two nurses' orders) |

Concurrent requests with the same key are serialized by a transaction-scoped PostgreSQL advisory lock on
(nurse, key), and `V9__order_idempotency_key.sql` adds a unique index on `(nurse_id, idempotency_key)` as the last
line of defence. The nurse's Thymeleaf form carries a hidden key generated when the page opens, so submitting it
twice shows one order. Tests: `OrderBOTest`, `OrderIdempotencyIT` (including 6 simultaneous clicks → one order),
`UiPagesIT`. The Next.js app (`web/`) can send the header too: a follow-up for its owner.
