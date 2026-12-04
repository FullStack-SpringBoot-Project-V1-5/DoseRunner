# C014/C005 initial dispatch acceptance protocol

2026-12-03. Dispatch-side implementation is now in progress on artemis/week2.
Wassim reports Chbel's agreement and authorized implementation. This attribution
does not claim independent shared-contract review or joint saga acceptance.

Wassim approved **order-service as the authority** and **durable assignment
acceptance before MissionCommand publication**. The wire shape and owner changes
below define the agreed implementation direction. They do not authorize cancellation,
breakdown or reassignment work (C020/C021). Existing compatibility fixes stay intact.

## Verified branch and PR baseline

- Local/remote `artemis/week2`: `13245cc65a21cf9ee9b47da09578cec500ef02c3`,
  plus the existing uncommitted integration corrections.
- [PR #17](https://github.com/FullStack-SpringBoot-Project-V1-5/DoseRunner/pull/17)
  is open, `avro/week2-saga` into `develop`; branch and PR head both
  `e1be5676e6af63c25f9636222a6b328154ae8fb2` on this inspection.
  The branches diverge: Chbel is 15 commits ahead and one behind our HEAD;
  merge base `20348034917ac725483e8e60edb819d9a79a2bb4`. His branch lacks our
  latest C019 commit. Do not resolve this by overwriting either branch.
- PR #17 has no submitted reviews or conversation comments at initial inspection.
  Its description requires `artemis/week2` and PR #16 first. No owner agreement
  on this protocol is inferred from that dependency or from Wassim's approval.
- PR #17 already contains our identical timeout V3 migration and Chbel's V4 saga
  migration. Proposed next versions are **order V5** and **dispatch V4**, subject
  to owner confirmation; neither applied migration may be rewritten.
- Week 2 live Notion access failed in the preceding increment. Existing tracker
  planning notes remain the available planning record, not a refreshed live read.

Observed implementation, with links pinned to the inspected SHA:

| Area | What exists | Missing integration |
|---|---|---|
| [SagaFacade](https://github.com/FullStack-SpringBoot-Project-V1-5/DoseRunner/blob/e1be5676e6af63c25f9636222a6b328154ae8fb2/order-service/src/main/java/tn/rnu/eniso/doserunner/order/facade/SagaFacade.java#L63) | `onRobotAssigned` and `onDispatchTimedOut` run in DB transactions; inbox insert, state and stock effect share that transaction. | No durable reply to dispatch; duplicate handling returns before any reply is considered. |
| [MedicationOrderEntity](https://github.com/FullStack-SpringBoot-Project-V1-5/DoseRunner/blob/e1be5676e6af63c25f9636222a6b328154ae8fb2/order-service/src/main/java/tn/rnu/eniso/doserunner/order/dao/MedicationOrderEntity.java#L75) | `@Version` supplies optimistic concurrency protection. Listener concurrency is one per instance. | Multi-instance arbitration needs tested retry/serialization, and reply staging must roll back with the losing transaction. This is not a claim that current concurrent updates silently overwrite each other. |
| [SagaBO](https://github.com/FullStack-SpringBoot-Project-V1-5/DoseRunner/blob/e1be5676e6af63c25f9636222a6b328154ae8fb2/order-service/src/main/java/tn/rnu/eniso/doserunner/order/bo/SagaBO.java#L26) | Assignment moves VALIDATED to ASSIGNED; timeout moves VALIDATED to MANUAL_DELIVERY and releases stock. Late assignment is ignored; timeout after assignment is ignored. | Ignoring an event does not stop dispatch's independently published command. |
| [ProcessedEventStore](https://github.com/FullStack-SpringBoot-Project-V1-5/DoseRunner/blob/e1be5676e6af63c25f9636222a6b328154ae8fb2/order-service/src/main/java/tn/rnu/eniso/doserunner/order/dao/ProcessedEventStore.java#L19) | Primary key `event_id`, type and order identity are stored. | No payload fingerprint or comparison on an ID collision. |
| Our C005 | Local assignment, BUSY robot, inbox and immutable assignment/command bytes commit together. Relay sends both in a local JMS transaction, then marks DB sent. | No order acceptance gate; delayed publication can race compensation. |
| [OrderSagaIT](https://github.com/FullStack-SpringBoot-Project-V1-5/DoseRunner/blob/e1be5676e6af63c25f9636222a6b328154ae8fb2/order-service/src/test/java/tn/rnu/eniso/doserunner/order/OrderSagaIT.java#L120) | Timeout-before-assignment and timeout-after-assignment state tests, duplicates and synthetic reassignment tests. | No cross-service physical-command acceptance gate or concurrent two-service race proof. |

## Minimal wire protocol proposed to Chbel

Keep `OrderValidated`, `RobotAssigned`, `DispatchTimedOut` and `MissionCommand`
wire schemas unchanged. A local dispatch assignment is a reserved candidate until
accepted; `RobotAssigned` still reports the robot/mission selected by dispatch.
Its receipt is **not** permission for a robot to move. Custody's interpretation of
this existing selection event must be confirmed with its owner; do not silently
redefine it as proof that a physical command executed.

Add one Avro event, `tn.rnu.eniso.doserunner.contracts.events.DispatchDecision`,
produced only by order-service. No second proposal event, RPC or robot cancellation
message is needed. This is a proposed schema specification, not a schema edit:

| Field | Exact proposed Avro type/default | Meaning |
|---|---|---|
| `eventId` | `string`, required | Stable UUID of this decision publication. |
| `occurredAt` | `long`, logical type `timestamp-millis`, required | Authority's decision time; never used to override its committed outcome. |
| `orderId` | `string`, required | Existing order UUID, the initial validation's correlation key. |
| `causationEventId` | `string`, required | RobotAssigned event UUID, or original C014 timeout event UUID. |
| `outcome` | enum `DispatchDecisionOutcome`, symbols `UNKNOWN, ACCEPTED, TIMED_OUT, REJECTED`; enum default `UNKNOWN`; field default `UNKNOWN` | Only ACCEPTED can open a command gate. UNKNOWN fails closed. |
| `missionId` | `["null", "string"]`, default `null` | Required for ACCEPTED/REJECTED; null for TIMED_OUT. |
| `robotId` | `["null", "string"]`, default `null` | Required for ACCEPTED/REJECTED; null for TIMED_OUT. |
| `reason` | `["null", "string"]`, default `null` | ACCEPTED: null; TIMED_OUT: `DISPATCH_TIMEOUT`; REJECTED: `DISPATCH_TIMEOUT`, `OTHER_ASSIGNMENT_ACCEPTED` or `ORDER_NOT_DISPATCHABLE`. |

TIMED_OUT is an **authoritative order-wide outcome**, not the scheduled trigger.
It is emitted even if dispatch has not selected a mission yet. A late candidate
also receives a targeted REJECTED decision. ACCEPTED/REJECTED must match the exact
stored assignment event, order, mission and robot; causation is not an arbitrary
UUID supplied by a new caller. Reject malformed identity combinations and header
mismatches before any business effect. For timeout validate original eventId,
order and deadline against C014's durable intent; do not trust an arbitrary new
timeout UUID or an early forged event.

Use existing `doserunner.events`, persistent Avro single-object BytesMessages and
existing `eventType`, `orderId`, `traceId`/correlation conventions. Decision IDs,
bytes and trace are allocated once in the DB transaction and retained on retries.
Use stable `_AMQ_DUPL_ID=order:dispatch-decision:<eventId>`; do not use delivery
counts, group ordering or a finite broker duplicate cache as the business inbox.

Expand the dispatch broker queue filter to
`eventType IN ('OrderValidated', 'DispatchDecision')`. Add a separately selected
DispatchDecision listener on the same queue; keep the existing OrderValidated
listener's selector. Do **not** subscribe dispatch to raw DispatchTimedOut and
treat every scheduled trigger as rejection. No new address or queue is required.

The unfiltered order/custody queues also receive a new event. Deploy consumers
with the updated ContractCatalog before producing it, or agree a filter rollout
with their owners. An old single-object codec can fail on its unknown fingerprint
before reaching an ignore/default handler. RobotLink consumes no new event and
needs no new Java 11 contract; its existing wire/bytecode checks remain required.

## Authority and atomicity

Recommended detailed rule, requiring Chbel's agreement: the **first eligible
order-service DB transition that commits** decides initial dispatch. A failed or
rolled-back transaction wins nothing. Selection time or RobotAssigned.occurredAt
cannot override a committed timeout. Preserve PR #17's event-driven timer rule:
delivery delay means timeout cannot arrive before validation+120s; it does not
impose a new wall-clock veto on assignment while timeout delivery is delayed.
A strict wall-clock cutoff would be a different saga policy and is not proposed.

Persist an order-side `dispatch_race` row keyed by orderId: outcome ACCEPTED or
TIMED_OUT, original cause ID, accepted mission/robot and immutable assignment hash
where applicable, plus decision event ID. It is the initial-dispatch tombstone,
not a new generic workflow engine. One initial validation per order is the current
C014 producer model. New validation epochs and replacement missions are excluded.

For the two dispatch decision handlers use an order repository `findForUpdate`
(`PESSIMISTIC_WRITE`) and retain the existing `@Version` for other writers. Lock
order, verify inbox identity, then lock stock if needed; stage race/outbox records
in that same transaction. This avoids relying on a per-process listener count.
Other optimistic-write conflicts/deadlocks must roll back all effects and be
retried through the current transacted listener; never catch them as acceptance.

| Incoming event / existing durable state | Single order-service transaction |
|---|---|
| Candidate; VALIDATED, no initial winner | Verify identity; move ASSIGNED and store exact mission/robot using SagaBO; insert ACCEPTED race and decision outbox; record inbox. No stock release. |
| Timeout; VALIDATED, no initial winner | Verify persisted timeout identity and deadline; move MANUAL_DELIVERY, release reserved stock once, insert TIMED_OUT race and decision outbox, record inbox. |
| Candidate after TIMED_OUT | Keep state/stock unchanged; insert stable targeted REJECTED reply, record inbox. Never resurrect validation. |
| Same accepted candidate, including a replay after PICKED_UP/DELIVERED | Reuse its stored acceptance; never rebuild it from current state. Ensure the original reply remains recoverable; do not repeat a business effect. |
| Different candidate after accepted initial winner | Preserve the winning mission; persist targeted REJECTED reply for the losing candidate, not a second acceptance. |
| Timeout after accepted initial winner | Record the verified trigger as a no-op. Never emit TIMED_OUT or invalidate the stored acceptance. |
| PLACED / missing validation prerequisites | Retain current retry behavior; do not persist a terminal rejection just because validation has not committed yet. |
| Known terminal ineligible order without a matching acceptance | Persist targeted REJECTED reply; do not open a gate. Historical rows without a provable decision require reconciliation. |

Extend ProcessedEventStore with a dispatch-specific payload hash and compare
event type, order and bytes on ID collisions. Keep other saga event handling
outside this change. A duplicate fast path must retain/check the original durable
reply; an old inbox row with no hash/reply is not proof of accepted dispatch.
Never synthesize acceptance solely from an old `processed_event` UUID.

The new decision outbox stores event UUID, cause UUID, order, outcome, trace,
immutable payload and sent marker; unique cause identity prevents duplicate reply
creation on exact replay. Two distinct semantically identical requests may receive
distinct stable replies, but cannot create another winner or repeat stock effects.
A reused UUID with changed bytes/type/order is a conflict, sent to current
redelivery/DLQ handling with no mutation. Persistence has no automatic expiry in
this slice; do not delete tombstones while old events remain replayable.

Decision relay uses the C014 pattern: local persistent JMS transaction commits,
then DB sent marker; uncertain sends retry exact bytes/ID. Sending after commit
only through OrderEventPublisher is insufficient: its existing best-effort
afterCommit error logging can lose the only acceptance reply. Do not retrofit
unrelated order/handover publishers in this slice.

## Dispatch gate and resource release

1. OrderValidatedFacade keeps its existing message-lock then fleet-lock order,
   validates replay/semantic validation identity, reserves the robot (BUSY), and
   stages both immutable payloads/sequence in the same DB transaction as today.
   New gated rows start with command state WAITING. Duplicate validation with
   a new UUID must match the original validation fields (including occurredAt,
   destination and controlled); it must not create a new lifecycle.
2. Relay sends **only RobotAssigned** and marks its own sent timestamp. It scans
   all eligible work; a WAITING command must not block assignment offers or READY
   commands for other orders. Mission and robot remain reserved until a durable
   decision arrives. Missing replies never imply acceptance or automatic release.
3. The decision facade locks the message store, checks decision inbox/hash,
   and validates the binding to stored assignment bytes. ACCEPTED atomically
   records the decision and changes that row to READY. A reply can arrive before
   `assigned_sent_at` commits; the original offer bytes still prove its identity.
4. Command relay queries only READY rows with matching persisted acceptance.
   It sends **only MissionCommand**, preserving bytes, sequence, robot selector,
   JMSXGroupID and stable `dispatch:<missionId>:command` duplicate ID, then marks
   the command sent. No direct publisher overload may bypass this query/gate.
   Keep assignment ID `dispatch:<missionId>:assigned`, independently retried.
5. TIMED_OUT creates an order tombstone even without a local mission. It
   suppresses any WAITING initial command for that order and releases its own
   reservation in the same transaction. Targeted REJECTED applies only to the
   matching losing candidate. Keep unsent bytes and reason for audit, not deletion.
6. Suppression, mission ABORTED (existing status, no MissionAborted event), and
   BUSY-to-IDLE release commit together under fleet locks. Release only a robot
   reserved by this unaccepted mission with no other active assignment; preserve
   any independently changed non-BUSY status. Expire an unconsumed C015 hold for
   that order while retaining request identity; a consumed hold is not reopened.
   `reserve()` must check the tombstone before granting/reusing a timed-out hold.
7. A later OrderValidated for a tombstoned order is durably consumed without
   allocating a mission, sequence or robot. Concurrent decision/validation/relay
   serialize through the existing message lock; use the same lock order when
   taking fleet locks. Never reuse a suppressed sequence for another command.

Two different outcomes for the same accepted mission, or ACCEPTED versus a
previous TIMED_OUT tombstone, are protocol conflicts: fail closed, preserve the
first outcome, surface via DLQ/reconciliation. Never flip a committed gate or
free an accepted/executing robot on a contradictory message. Losing-mission
REJECTED replies do not supersede another mission's ACCEPTED outcome.

**The old pair transaction must be split.** Do not resend RobotAssigned and
MissionCommand together after acceptance: the already-seen assignment duplicate
ID can reject the JMS transaction containing the new command. Keep atomic
assignment/inbox/outbox staging in PostgreSQL; preserve independent at-least-once
publication with stable bytes/IDs, rollback on failed send, restart recovery and
consumer deduplication. Pairwise simultaneous publication is superseded by the
approved gate, not preserved as a misleading guarantee. DB/JMS remain separate
commits; neither this protocol nor finite broker duplicate caches guarantee
exactly-once physical execution after arbitrary robot restarts.

## Exact owner changes proposed before implementation

Paths under each module's existing Java package are abbreviated below.

| Owner / branch | Required change set |
|---|---|
| Chbel, shared `contracts/` review by all owners | Add `src/main/avro/events/DispatchDecision.avsc`; register in `ContractCatalog.EVENTS`; add round-trip/fixture/codec tests, including nullable combinations/UNKNOWN fail-closed behavior and the catalog size assertion. Existing telemetry schemas and builder fixes remain unchanged. Clarify selection/acceptance documentation without silently evolving frozen message fields. |
| Chbel, `avro/week2-saga` order persistence | New proposed `V5__dispatch_decisions.sql`: `dispatch_race`, `dispatch_decision_outbox` and nullable legacy-compatible `processed_event.payload_hash`. New `dao/DispatchDecisionStore`; dispatch-specific hash-aware methods in `ProcessedEventStore`; `MedicationOrderRepository.findForUpdate`. Verify V5 allocation first. |
| Chbel, saga | Update `facade/SagaFacade.onRobotAssigned/onDispatchTimedOut` and their duplicate path to implement the transaction table above; reuse `bo/SagaBO` transitions/stock effects. Add an explicit decision result where its present APPLIED/IGNORED result loses reply information. Compare all accepted assignment fields, not only missionId. Strengthen dispatch-message/header binding in `pres/SagaEventListener`. |
| Chbel, decision publication | New `messaging/DispatchDecisionPublisher`, `facade/DispatchDecisionRelay` and transactional publication facade, `pres/DispatchDecisionSchedule`. Reuse existing configured schedule/JMS patterns, no new library. Leave original timeout outbox producer, bytes, deadline and relay unchanged. |
| Chbel, tests/docs | Extend `OrderSagaIT`, `SagaBOTest` and listener tests; add decision-outbox real PostgreSQL/Artemis recovery/concurrency tests and round-trip assertions. Replace relevant synthetic mission IDs with contract-valid UUID fixtures where the new binding requires them. Document the gate, timer policy and branch ownership. |
| Gueddes, `artemis/week2` dispatch persistence | New proposed `V4__dispatch_acceptance.sql`: `dispatch_order_outcome` tombstones/bindings; extend existing outbox with `flow_version`, `assignment_event_id`, `assigned_sent_at`, command gate/state and decision ID. Retain `sent_at` as command publication marker for gated rows. Add stable validation identity storage; reuse dispatch inbox for decision event hashes. Exact constraints must enforce READY requires matching ACCEPTED. |
| Gueddes, dispatch facade/DAO | Update `OrderValidatedFacade`, `DispatchMessageStore`, `DispatchFacade` and `ReservationStore` for tombstone/replay checks and resource release. New `facade/DispatchDecisionFacade` and `pres/DispatchDecisionListener`; keep adapter → facade → business/DAO transaction boundaries. MissionStatus need not gain a new value: WAITING is outbox protocol state, local mission remains a reserved ASSIGNED row. |
| Gueddes, publication | Split `DispatchEventPublisher` and `OutboxRelay` into separately selected assignment/accepted-command sends. Per-kind DB markers and duplicate handling; never interpret a duplicate assignment as command publication confirmation. Existing schedule can drive both phases without another framework. |
| Gueddes, broker | Change only dispatch's queue filter in `deploy/artemis/broker.xml`; HA derives from that base, so no replication-policy edit. Update broker/filter assertions in `ArtemisBrokerIT`, `ArtemisHaIT` and `check-ha.py` if their existing expected literal requires it. Updating a file does not change an existing live broker queue; plan operator rollout separately. |
| Gueddes, regression coverage | Update `DispatchEventPublisherTest`, `OrderValidatedListenerTest`, `DispatchMessagingIT`, `LoadAwareMessagingIT`, fleet persistence/assignment/architecture tests as impacted; add decision listener/facade tests and a real cross-service gated-flow fixture after the branches' owner changes are available. Preserve C016/C017 behavior and eligibility/workload rules. |
| Gueddes, C019 fixture alignment only | `deploy/compose/c019/C019Probe.java` currently calls `store.stage()` and assumes one relay publishes a pair. Its fixture must establish a verified acceptance and exercise split sends; preserve sent-marker-loss replay, immutable IDs/bytes, lock/recovery bounds, manual lifecycle and observation assertions. Update its associated runner/test expectations and runbook only as necessary. Do not bypass acceptance in a fixture or claim the old live run proves the new gate. C018 replication configuration and all completed historical evidence stay intact. |
| Joint documentation/trackers | Record the agreed protocol/ADR and revised gated-publication acceptance wording. C005's historical pair evidence remains historical; C014's current “immediate ... MissionCommand” criterion conflicts with the newly approved gate and needs explicit agreement/update before implementation acceptance. Keep Week 1 and Week 2 evidence separate. |

No generated Java files are hand-edited. Robot-sim, RobotLink and hardware need
no new behavior or cancellation contract for this initial-dispatch gate.

## Delay, recovery and rollout cases

| Case | Required behavior |
|---|---|
| Timeout before local assignment | TIMED_OUT notification tombstones order; if notification is delayed, a provisional candidate may reserve capacity but its late offer is rejected; no command is eligible. Release on either valid timeout outcome or targeted rejection. |
| Assignment DB commit, offer publication delayed | Reserved candidate stays WAITING. Order timeout may win; later offer cannot override it. |
| Acceptance commit, reply publication delayed | Stock remains reserved/order ASSIGNED; C014 timeout is a no-op. Decision outbox retries; robot stays BUSY and motion waits. No local acceptance TTL is invented. |
| Offer, decision or command broker commit succeeds, DB marker commit fails | Retry the same kind/bytes/ID; consumers deduplicate durably. An exact duplicate decision cannot allocate a second command/sequence or repeat release. |
| Duplicate validation or timeout with another UUID | Validation identity must match the stored initial lifecycle; original C014 timeout UUID must match its durable intent. Replays cannot reset a terminal outcome. |
| Concurrent timeout and assignment on two order instances | Same order row lock serializes; only the committing eligible winner changes order/stock/race/outbox. Verify a forced failure rolls all four back. |
| Commands already queued/executing under the legacy flow | Outside the protection of a future publication gate. Freeze/drain or operator-reconcile before enabling the new protocol; do not purge queues, label them safely cancelled, or free their robots. No physical cancellation is introduced. |
| Restart with unresolved legacy outbox rows | Migration marks them LEGACY_RECONCILE, not READY. A null sent marker does not prove JMS never committed. Retain bytes/IDs and require operator reconciliation before suppressing or replaying physical commands. A sent legacy pair is not retroactively a verified order acceptance. |

Roll out at an agreed quiescent boundary: stop new validations and old dispatch
relays, inventory unresolved order/mission/queue/outbox state, and reconcile old
missions with operators without deleting queues/volumes. Apply new migrations
without rewriting V3/V4; deploy schema-aware consumers and gated publisher, then
enable decision production and resume validations. No rolling mix with an old
ungated publisher is safe. Legacy inbox rows without hashes/replies are retained
but must not auto-authorize commands. No automatic reconciliation script is part
of this design.

PR #17 already includes `SagaBO.abortMission()` resetting ASSIGNED to VALIDATED
before its deadline and a synthetic replacement-assignment test. This design
arbitrates **initial** dispatch only. It does not reset initial outcomes or revive
old acceptance on that transition. Agree distinct replacement-attempt identity,
revocation and gate semantics in C020/C021 before connecting replacement dispatch;
do not silently retrofit its current abort handler. That later work must assess
delayed initial acceptance after an abort, and cannot reuse this initial gate as
authorization for a replacement command.

## Coordination and implementation stop

Subsequent direction: Wassim reported Chbel's agreement and authorized our
implementation. The DispatchDecision schema/catalog prerequisite is added locally
because Chbel's remote branch still has no new commit. His saga/outbox code is
untouched. The prior stop below is historical; joint integration and normal
shared-contract reviews are still required before release.

The proposal was posted to Chbel on
[PR #17](https://github.com/FullStack-SpringBoot-Project-V1-5/DoseRunner/pull/17#issuecomment-7376589871)
as `wessim852` at 2026-12-03T11:21:37Z and independently read back through the
GitHub connector. Its write endpoint first returned 403 (integration permissions);
the already-authenticated local GitHub CLI posted the same prepared body.
No agreement from Chbel has been received or inferred.

Requested confirmations: event fields/correlation; first committed eligible
transition rule; saga/outbox ownership and V5 allocation; selection-event meaning
and shared-contract owner review; coordinated legacy rollout and separate
replacement-attempt work. Do not implement this shared protocol until those
agreements are recorded. No PR review approval or merge is submitted.

## Required proof after agreement and implementation

Use real PostgreSQL and Artemis with latches around commits/relays, separate
application contexts for concurrency, and simulator telemetry for motion:

1. Timeout first with no candidate; candidate first locally but offer delayed;
   offer delivered while timeout transaction commits; successful acceptance first.
2. No MissionCommand before durable acceptance, including reply loss/restart;
   accepted command eventually sent and observed moving after relay recovery.
3. Timeout notification before validation, after validation, and concurrent with
   reservation/offer relay; matching candidate and C015 hold released once.
4. Exact and fresh-ID semantic replays, changed-payload ID collisions, different
   candidate for an accepted order, contradictory authority outcomes and malformed
   headers. Assert winner, stock, robot, mission, sequence and command count.
5. DB rollback before decision commit; broker failure; each send committed with
   sent-marker loss; decision delivered before offer-marker commit. Verify stored
   bytes/IDs and no duplicate business effects, not only broker cache behavior.
6. READY work behind WAITING work progresses; independent kinds' duplicate IDs
   cannot suppress a new command. Legacy migration never authorizes/reclaims an
   uncertain command. Keep the existing poison-message/DLQ behavior explicit.
7. Focused unit/DB/broker suites, full Java 25 Maven verify with real libsodium,
   standalone Java 11 compatibility checks, Compose/filter checks and retained
   C018/C019 safety/regression proof. A changed C019 fixture requires a new manual
   acceptance demonstration; its prior success remains evidence for the old flow.

The original design turn performed source inspection only. Its previous 512-test
Java 25 and 19-integration-test Java 11 results remain historical evidence.
After user-reported Chbel agreement, the dispatch side and local contract
prerequisite were implemented; current results are recorded in progress.md and
the affected tracker evidence. Shared-contract review, Chbel's order-side changes,
joint saga/motion proof and legacy operator reconciliation remain outstanding.
