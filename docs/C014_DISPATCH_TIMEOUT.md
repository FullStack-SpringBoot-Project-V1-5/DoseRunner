# C014 — durable scheduled DispatchTimedOut

Status: scheduling implemented for review; C014 remains **in_progress**. Logical
cancellation and the joint saga acceptance checks remain Chbel's work.

2026-12-03 continuation: the dispatch-side acceptance gate is implemented locally
following user-reported Chbel agreement. The current protocol and owner changes
are in [C014_C005_ASSIGNMENT_ACCEPTANCE_PROTOCOL.md](C014_C005_ASSIGNMENT_ACCEPTANCE_PROTOCOL.md).
Dispatch publishes selection first, then waits for durable order-service
acceptance before publishing a command. The new decision contract and expanded
dispatch queue filter supersede the historical no-contract/filter-change scope
below. The original timeout producer and its reliability semantics are preserved;
Chbel's saga implementation and joint demonstration remain separate dependencies.

## Approved scope and baseline

On 2026-11-30 Wassim authorized implementing the scheduling mechanism in
**order-service**, the sole producer named by the frozen DispatchTimedOut schema.
This explicitly expands C014's original dispatch-service/docs allowed paths to
the dedicated order-service classes, V3 migration, validation hook and tests
listed in `feature_list_week2.json`. It does not authorize other saga behavior.
Week 1's tracker and frozen contracts remain unchanged.

Branch: `artemis/week2`, based on `origin/develop` at
`65472534376e4aa29aed110b18ea8ba52ec26f59`. Published Week 1 dispatch and order
implementations are ancestors of that baseline; C004 and C005 are passed.
There was no pre-existing timeout producer in either service. The existing
dispatch outbox requires a mission and an assignment/command pair, so it cannot
represent an unassigned order. Order-service's existing event publisher sends
after commit and logs publication failures without a durable retry.

## Implementation

`OrderFacade.validate` calls `DispatchTimeoutIntentFacade.record(orderId, now)`
before announcing OrderValidated. The intent facade requires an existing
transaction. Order validation and the intent therefore commit or roll back
together; a failed intent insert prevents validation from committing. Dispatch's
separate assignment transaction cannot erase the intent when no robot is eligible.
There is no new dispatch publisher or assignment dependency.

The origin is the same `now` used for OrderValidated, truncated to milliseconds
as its existing Avro mapper does. The deadline is that timestamp plus **120
seconds**. DispatchTimedOut.occurredAt records this deadline (the timeout fact's
time), including when publication is overdue. A dedicated PostgreSQL outbox
stores the first UUID, encoded Avro single-object bytes, deadline and trace.
The shared AvroMessageCodec supplies the encoding; schemas are unchanged.

The primary key is orderId: this model supports the existing single validation
lifecycle per order. Replaying the same validation timestamp preserves the first
identity, trace, payload and deadline, including after publication. A different
timestamp for that order is rejected rather than silently scheduling again.
Request traceId is preserved; absent traces receive a stored UUID fallback.

`DispatchTimeoutSchedule` invokes the transactional relay every second. The
relay locks one pending row with `FOR UPDATE SKIP LOCKED`, allowing concurrent
workers without simultaneous publication of the same intent. A separate
`DispatchTimeoutPublicationFacade` suspends the database transaction while the
JMS operation completes. This boundary matters: Spring may synchronize a JMS
session with a transaction scope, so simply calling JmsTemplate.send from the
database transaction could defer its commit until after the database commits.

The publisher creates a dedicated, locally configured JmsTemplate per send.
After connection setup, its message creator sets deliveryDelay to
`max(0, deadlineMillis - clock.millis())`, immediately before sending. Configuration
is private to that invocation. Immediate order/dispatch templates are untouched.
Messages are persistent, with no TTL, on `Addresses.EVENTS`; they carry eventType,
orderId, traceId, JMSCorrelationID=traceId and the stable Artemis duplicate ID
`dispatch-timeout:<event UUID>`. Overdue events use zero delay.

The relay marks the row sent only after the publication facade returns, including
JMS transaction completion. Any other publication/DB failure retains pending
work for retry. An Artemis duplicate-transaction rejection confirms the same
immutable event was already accepted and permits completion of the database row.
Pending work is read from PostgreSQL after relay restart. No scheduled message
is physically removed or cancelled.

## Configuration and migration coordination

| Property | Default | Purpose |
|---|---|---|
| `doserunner.order.dispatch-timeout.delay` | `PT120S` | Production validation-to-deadline interval; tests override with `PT3S` |
| `doserunner.order.dispatch-timeout.relay-enabled` | `true` | Disable the scheduled relay while retaining durable pending intents |
| `doserunner.order.dispatch-timeout.relay-delay-ms` | `1000` | Delay between relay attempts |

The delay must be positive whole milliseconds. Keep the production interval at
120 seconds. The dedicated configuration does not change existing JmsTemplate
beans or require new dependencies.

`order-service/.../db/migration/V3__dispatch_timeout_outbox.sql` adds one table and
a partial pending index. The checked-out baseline and available Chbel remote
reference have only V1 and V2. **V3 is not reserved across unpublished teammate
branches:** Chbel may independently add a V3 saga migration. Reconcile versions
before integration/deployment. Once applied to a shared database, do not rename,
rewrite or repair an applied migration to conceal a collision. Other services'
V3 migrations use separate databases and are unrelated.

The existing Artemis `doserunner.events` multicast address has an unfiltered
durable order-service queue. Dispatch still filters OrderValidated. No broker
topology, queue filter or shared contract change is needed or included. Integration
tests subscribe with an isolated test consumer; no development broker is altered.

## Reliability boundary and remaining acceptance

This is at-least-once publication, with separate PostgreSQL and JMS commits.
A crash after broker acceptance and before database commit retries the same
bytes and UUID. Artemis suppresses it while its finite duplicate cache retains
the ID; cache eviction/clearing can allow another physical delivery. Durable
consumer deduplication remains necessary. No exactly-once business effect is claimed.

Synchronized producer/broker clocks are assumed. Delivery may be late due to
outages, backlog, connection setup or scheduling; it is never intentionally moved
to a new T+120 deadline on retry. The simple relay handles one row per second by
default and a repeatedly failing first row can delay later work. Sent rows are
retained to prevent logical rescheduling; no retention cleanup is introduced.
The existing OrderPlaced/OrderValidated after-commit publication loss window is
unchanged. Orders validated before this migration are not backfilled.

Not implemented: saga consumers, consumer processed_event storage, order state
changes, stock compensation or the late-assignment policy. A timeout still reaches
the broker after RobotAssigned; Chbel must ignore it atomically if the order has
progressed. Unassigned compensation, assigned-order ignore, duplicate business
effects and assignment-versus-timeout races require joint demonstration. C014
cannot pass on the scheduler tests alone.

## Verification

Tests use Java 25, the existing Maven wrapper and disposable PostgreSQL 16.16 /
Artemis 2.44.0 containers. The new IT has its own database and broker to prevent
cached application contexts from other tests consuming its pending rows.

Focused command:

```sh
rtk proxy env JAVA_HOME=/run/current-system/sw/lib/openjdk MAVEN_USER_HOME=/tmp/doserunner-maven \
  ./mvnw -B -ntp -Dmaven.repo.local=/tmp/doserunner-maven/repository \
  -pl order-service -am \
  -Dtest=DispatchTimeoutIntentFacadeTest,DispatchTimeoutPublisherTest,OrderFacadeTest,PyramidArchitectureTest \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dit.test=DispatchTimeoutIT,OrderEventPublishingIT \
  -Dfailsafe.failIfNoSpecifiedTests=false verify
```

The IT verifies actual validation and immediate OrderValidated publication,
no early delivery, persistent delayed Avro with correlation, rollback of order
and intent, intent-write failure, concurrent producer replay, conflicting replay,
real broker authentication failure/retry, failure after broker commit followed by
duplicate suppression, concurrent relays, and automatic overdue publication after
recreating the relay worker's Spring context. This is a worker-context restart,
not a broker restart or a process/host power-loss test. No dispatch/saga service
runs inside that fixture; existing C005 tests separately exercise no-capacity
rollback and immediate RobotAssigned/MissionCommand publication.

Full Java 25 reactor verification also requires the documented NixOS libsodium
path for the required native tests; exact executed command and counts are recorded
in progress.md and the C014 tracker evidence. Hosted CI, live deployment and
cross-service logical cancellation are not claimed.

Final local results (2026-11-30): focused **35 tests** (25 Surefire + 10 Failsafe),
full reactor **387 tests** (323 Surefire + 64 Failsafe), all with **0 failures,
0 errors and 0 skips**. All 11 reactor entries succeeded; native checks ran.
Dispatch's unchanged 121-test regression set passed, including 9 DispatchMessagingIT
and 5 ArtemisBrokerIT tests. `git diff --check`, new-file whitespace and scope
checks passed. Original development containers were preserved.

Changed implementation files: validation hook and its existing unit test; six
new dedicated classes (`DispatchTimeoutStore`, `DispatchTimeoutIntentFacade`,
`DispatchTimeoutRelay`, `DispatchTimeoutPublicationFacade`, `DispatchTimeoutPublisher`,
`DispatchTimeoutSchedule`); V3 migration; three new test classes
(`DispatchTimeoutIntentFacadeTest`, `DispatchTimeoutPublisherTest`, `DispatchTimeoutIT`).
Supporting changes are this document, C014 in the separate Week 2 tracker,
progress.md and session-handoff.md. No other feature record or Week 1 tracker changed.
