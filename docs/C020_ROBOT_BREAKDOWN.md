# C020 — Robot-sim breakdown and MissionAborted event publication

## 2026-12-18 — Joint fixture follows PR #19 abort handling

C020 remains **passed** following its prior independent approval and publication
as `4e48821`. This section supersedes historical pending-review statements below.
The current follow-up changes only the joint fixture/runner and documentation;
it has no new independent review. Wassim subsequently authorized publishing only
these three paths; local harness files, C017 and C022 remain excluded.

`C020SagaIT` now spies `DispatchArbitrationFacade`, including its duplicate-call
verification. PR #19 moved `MissionAborted` handling there from `SagaFacade`.
All existing assertions remain: active and accepted waiting missions abort before
pickup with reserved stock retained; a post-pickup abort requires manual delivery
without restoring consumed stock; replay produces one processed-event receipt
and no additional stock/decision effect. No teammate production code changed.

Fresh NixOS Java **25.0.5.1** / Maven **3.9.16** joint verification against PR #19
head `7ac1d23c0ef2821c45238277ecdc3bdeb4e25980` passed **24 tests**:
`C020SagaIT` 2, `OrderSagaIT` 8 and `DispatchArbitrationIT` 14, with zero
failures/errors/skips, using isolated real PostgreSQL and Artemis. The simulator
classes are an immutable copy of the current build at HEAD `7af61bf`.
Evidence: `/tmp/c020-spy/{result.json,inputs.json,reports/,maven.log}`.
The updated runner also passed the same24 tests end-to-end using `--archive` and
`--sim-classes`; `/tmp/c020-spy-runner/` retains its inputs, result and reports.
These two runs overlap; they are not48 distinct tests.
This is automated compatibility verification, not teammate-attended sign-off,
hosted CI or a new full-stack deployment. The full root reactor was not rerun for
this fixture-only follow-up; retained C022 Java25 clean verification passed574.

The runner now defaults to this PR #19 revision and accepts its GitHub tarball
with `--archive`, recording archive, fixture, runner and simulator hashes. This
avoids fetching Git refs when the pinned commit is absent locally. The archive
must correspond to `--revision`; download by the full SHA as shown here:

```sh
rtk proxy sh -c 'gh api repos/FullStack-SpringBoot-Project-V1-5/DoseRunner/tarball/7ac1d23c0ef2821c45238277ecdc3bdeb4e25980 > /tmp/c020-pr19.tar.gz'
rtk proxy env JAVA_HOME=/run/current-system/sw/lib/openjdk \
  MAVEN_USER_HOME=/tmp/doserunner-maven \
  JAVA_TOOL_OPTIONS=-Ddoserunner.sodium.lib=/nix/store/gaaqqkh7pvr85vh2vdclw8z2m4w1lq8q-libsodium-1.0.20/lib/libsodium.so \
  LD_LIBRARY_PATH=/nix/store/dj06r96j515npcqi9d8af1d1c60bx2vn-gcc-14.3.0-lib/lib \
  python3 robot-sim/src/test/joint/run-joint.py \
  --revision 7ac1d23c0ef2821c45238277ecdc3bdeb4e25980 \
  --archive /tmp/c020-pr19.tar.gz --evidence /tmp/c020-joint-pr19-new
```

Compile `robot-sim` first, or pass an immutable current build using
`--sim-classes`. Evidence must be a new directory outside the repository.
Existing development databases/volumes, frozen contracts, C021 and C022 stay
unchanged. No production change, merge or PR write is included.

## 2026-12-14 — Shutdown review follow-up; in_progress

The independent complete-C020 review requested changes for one Medium finding:
an interrupted active abort send could fall through to the waiting send after
shutdown began. Review: `/tmp/c020-independent-review.md`.

SimulationFleet now checks `closed` and the current thread's interrupt flag at
each abort iteration and again after preparing bytes, before publishing. It
stops further attempts on shutdown/interruption, retains pending facts, and
preserves the existing failure/backoff handling. An ordinary active-send failure
still permits the waiting send; only the failed active event is retried.

New regressions exercise real scheduled shutdown while the active abort is
blocked, both with the publisher restoring the interrupt flag and clearing it;
close completes and no waiting publication/preparation starts. A separate
interruption-only case preserves the flag and later retries both events. The
ordinary-failure case checks active/waiting/active send order and no waiting retry.

Fresh focused clean verification passed **49 tests = 41 Surefire + 8 Failsafe**,
zero failures/errors/skips, five selected simulator suites. This selection is
SimulationFleetTest, RobotBreakdownTest, MissionAbortedPublicationTest (8 cases),
RobotSimulationIT and RobotBreakdownIT; it differs from the earlier 49-test
selection below. Evidence: `/tmp/c020-shutdown-fix/focused-final.log`,
`focused-counts.json`, `focused-reports/`.

Fresh full clean Java25.0.4 / Maven3.9.16 verification passed **555 tests =
408 Surefire + 147 Failsafe**, 77 fresh XML suites, all12 reactor entries,
zero failures/errors/skips. Finished2026-12-14T14:39:20+01:00 in6m40s with the
documented Nix libsodium override and real native/DB/broker/HA suites.
Evidence: `/tmp/c020-shutdown-fix/full-verify.log`, `full-counts.json`,
`full-reports/`. Focused tests overlap this total. Reproduce the focused run:

```sh
rtk proxy env JAVA_HOME=/run/current-system/sw/lib/openjdk \
  MAVEN_USER_HOME=/tmp/doserunner-maven \
  repowise distill ./mvnw -B -ntp \
  -Dmaven.repo.local=/tmp/doserunner-maven/repository -pl robot-sim -am \
  -Dtest=SimulationFleetTest,RobotBreakdownTest,MissionAbortedPublicationTest \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dit.test=RobotSimulationIT,RobotBreakdownIT clean verify
```

The full command is the Java25/libsodium `clean verify` recipe below, executed
through `repowise distill`. `git diff --check` and the new test file whitespace
check are clean; final source/Git preservation and re-review hashes are retained
in `/tmp/c020-shutdown-fix/{preservation.json,manifest.json}`.

Initial restricted attempts could not initialize Mockito's JVM attachment;
an overlapping retry also lost a temporary Surefire booter. Both stopped before
the successful single clean run with required JVM/Docker access. These failures
are retained under `/tmp/c020-shutdown-fix/` and are not passing evidence.

**C020 remains in_progress pending focused independent re-review.** Producer
approval stays confirmed. The earlier manual and pinned-Chbel saga results below
are retained pre-fix evidence, not reruns or byte-for-byte proof for the changed
SimulationFleet class. No contract, teammate code, PR18 or C021 changes; no Git
publication. Process restart can still lose memory-only pending abort state.

## 2026-12-14 — Resumed publication scope

**Producer authorization confirmed by Wassim in this session:** shared approval
permits robot-sim as an additional MissionAborted producer using the unchanged
schema. This supersedes historical pending-approval statements below. The
confirmation is user-reported team agreement, not a newly submitted GitHub review.
Chbel's supplied message explicitly expects simulator publication for a joint
saga check, without replacement. No shared schema/catalog/producer-table edits
or PR #18 changes are required or made.

The approved partial breakdown implementation is preserved. A concrete
MissionAbortedPublisher freezes encoded bytes and metadata once per retained
abort. SimulationFleet retries each pending event independently at 1/2/4/8s,
capped at 8s indefinitely, measuring delay from failed-send completion with the
existing monotonic clock. Active is attempted before waiting; ordinary failure of one
does not prevent the other's attempt. Disabled robots still retry. Confirmed
JMS commit or Artemis's explicit ActiveMQDuplicateIdException retires the event;
other exceptions remain pending. This follows the existing dispatch publisher's
duplicate acknowledgement rule. Each send is its own persistent transaction,
so a duplicate active event cannot roll back a new waiting event.

Stable application metadata: eventType=MissionAborted, orderId, robotId, optional
original traceId, original JMSCorrelationID and
_AMQ_DUPL_ID=robot-sim:mission-aborted:<eventId>. Body UUID and occurredAt are
allocated by the approved breakdown code; timestamp-millis is the existing Avro
precision. JMSMessageID/JMSTimestamp are broker/provider send metadata and can
change across retries. Replays do not replace original execution metadata.

Limits remain approved: pending facts/encoded bytes/sent markers/disabled state
are memory only; process restart can lose unsent aborts or replay accepted work.
No database, repair endpoint, telemetry v2, broker filter, assignment-gate change,
compensation or C021 reassignment is introduced. Broker duplicate-ID caching is
finite; consumers still require eventId deduplication. Shutdown interrupts workers
and does not drain pending publications.

### Pre-fix verification evidence (retained)

- Focused simulator run: 49 tests (41 Surefire + 8 Failsafe), zero failures/errors/skips.
  Snapshot: `/tmp/c020-20261214-focused/`. A subsequent unrelated-JMS-error
  regression is included in the full verification below.
- Real Artemis RobotBreakdownIT: active/waiting persistent Avro aborts with exact
  IDs/timestamps/body metadata, successful commit followed by lost acknowledgement,
  stable retry, explicit duplicate-ID acknowledgement and no additional delivery;
  exact accepted replays, disabled-command deliveries 1/2/3 then DLQ and R-02 movement.
- Packaged manual demo PASS, 2026-12-14 13:00:33Z–13:02:28Z (114.6s): natural
  100% initial battery, 96 real one-second cells, 5% healthy then 4% disabled,
  two persistent aborts with original active/waiting correlation, no cell97 or
  waiting movement, replay acknowledgements, new disabled command DLQ and another
  robot moving. `/tmp/c020-20261214-manual-final/` retains telemetry, decoded aborts,
  commands, simulator/broker logs, result and shutdown. Child JVM140493 stopped
  (SIGTERM143); disposable broker closed. Runtime snapshot/classpath/JAR hash and
  driver log: `/tmp/c020-20261214-manual-runtime/`.
- Automated joint compatibility PASS: 20 tests, zero failures/errors/skips, on
  unchanged Chbel revision `7c5feef10342e097f6d7118c52372ff4da51bbb8` (PR17).
  C020SagaIT2 + existing OrderSagaIT8 + DispatchArbitrationIT10. Artifacts:
  `/tmp/c020-20261214-joint-verified/{result.json,inputs.json,reports/,maven-distilled.log}`.
  Two pre-pickup active/waiting orders return to VALIDATED with stock reserved;
  a post-pickup order becomes MANUAL_DELIVERY without restoring consumed stock.
  Deliberate replay without the broker duplicate header invokes the saga twice
  but retains exactly one processed_event receipt and no extra decision/stock effect.
  No replacement is produced. The fixture supplies simulator commands only after
  Chbel's durable matching ACCEPTED winner exists; simulator facade and real JMS
  publisher run against his real PostgreSQL/Artemis saga consumer. Reflection
  loads compiled simulator classes without a new production module dependency.
  Command listener/dispatch outbox gating are exercised by the separate broker
  and full-reactor tests; this joint fixture is not a new full-stack deployment.
  Chbel did not attend a live joint session; this is agent-executed verification
  against his pinned source, not teammate sign-off or a GitHub review.
- Full clean Java25.0.4 / Maven3.9.16 verification PASS: **551 tests = 404 Surefire
  + 147 Failsafe**, 77 fresh XML suites, all12 reactor entries successful, zero
  failures/errors/skips, 6m32s, finished2026-12-14T14:13:37+01:00. Includes the
  fourth publication unit test, real libsodium/custody and existing DB/broker/HA
  tests. `/tmp/c020-20261214-full-verify-final.log`,
  `/tmp/c020-20261214-full-counts.json`, `/tmp/c020-20261214-full-reports/`.
  At that pre-fix revision all18 simulator production class files matched the immutable manual/joint runtime
  snapshot byte-for-byte. Focused/full counts overlap; do not add them.
- `git diff --check` and new-file whitespace checks pass. Only robot-sim and this
  runbook have tracked changes; C020-only tracker/progress/handoff are local.
  All Git refs remain unchanged, index empty, HEAD7e45c2068b97067c34d45327fc066a635922500a.
  PR18 remains open/head24c9a59/updated2026-12-04T18:58:57Z. No staging, commit,
  push, PR write/approval or merge. Existing five development service IDs remain;
  pre-existing dispatch restart loop was left untouched. Snapshot:
  `/tmp/c020-20261214-review/development-preservation.json`.

### Acceptance criteria — technical evidence before shutdown review

| Tracker criterion | Executed evidence |
| --- | --- |
| Battery5 is operational; below5 triggers breakdown | RobotBreakdownTest boundary/final-cell cases and natural-depletion manual demo |
| Affected mission stops; independent robots work | RobotBreakdownIT and packaged manual no-cell97/no-waiting-motion/R-02 checks |
| Contract-valid persistent abort; stable identity under replay/uncertain send | MissionAbortedPublicationTest4, real-broker ambiguous commit/duplicate acknowledgement and active/waiting decoding; joint saga duplicate receipt/stock checks |
| No continued aborted movement; restart/publication limits documented | Immutable disabled snapshots and accepted replay tests; manual demonstration; memory-only limits above and restart test |

C020 previously passed these executed criteria; the subsequent review found the
shutdown issue described above. Current status is **in_progress**, pending focused
independent re-review after the fix. The earlier partial-scope approval is not
approval of the new publisher/retry code. No hosted CI, Java11/ROS verification,
new manual HA failover, custody ABORT-consumer integration or Chbel-attended
joint session is claimed. C021 remains pending and reassignment is absent.

Reproduce the focused/full checks with the README commands, Java25.0.4 and wrapper
Maven3.9.16. The packaged manual driver command in the historical recipe below
still applies, with success now requiring two persistent MissionAborted events.
The first full run stopped in unchanged custody tests because the shell did not
expose the default libsodium.so.23 name. The existing documented Nix library
loads successfully through SodiumInitCheck (sodium_init()=0); the full rerun uses
that process-only setting, without any custody/library code change:

```sh
rtk proxy env JAVA_HOME=/run/current-system/sw/lib/openjdk \
  MAVEN_USER_HOME=/tmp/doserunner-maven \
  JAVA_TOOL_OPTIONS=-Ddoserunner.sodium.lib=/nix/store/gaaqqkh7pvr85vh2vdclw8z2m4w1lq8q-libsodium-1.0.20/lib/libsodium.so \
  ./mvnw -B -ntp -Dmaven.repo.local=/tmp/doserunner-maven/repository clean verify
```

The initial failed environment run is retained at
`/tmp/c020-20261214-full-verify.log`; it is not passing evidence.
Historical PR #17 command below requires the old fixture at `4e48821`; the
current fixture uses PR #19 and the reproduction command above instead.
For the historical automated joint check (compile the simulator first):

```sh
rtk proxy env JAVA_HOME=/run/current-system/sw/lib/openjdk \
  MAVEN_USER_HOME=/tmp/doserunner-maven \
  python3 robot-sim/src/test/joint/run-joint.py \
  --revision 7c5feef10342e097f6d7118c52372ff4da51bbb8 \
  --evidence /tmp/c020-joint-new
```

The script refuses an existing evidence directory or a path inside the repository,
archives the pinned revision without checkout/merge/ref changes, and adds only
its test fixture to the disposable archive. Chbel production code stays byte-for-byte
at that revision. `--sim-classes` can point at an immutable current-build copy
when a separate clean verification is running. All tests use synthetic orders.
Initial joint fixture mistakes (constructor field order and stock reservation
expectation) are retained in `/tmp/c020-20261214-joint-1/` and
`/tmp/c020-20261214-joint-final/`; neither is successful evidence. The final
`joint-verified` run fixes the fixture only. The broker duplicate exception caught
by the first integration run was fixed in the publisher using the established
Artemis-specific acknowledgement rule; no teammate consumer changes were needed.

The older partial-scope approval does not cover this implementation. Stop for
independent review after full verification; no Git publication is authorized.

2026-12-04. **Independent simulator slice implemented; publication remains blocked
by pending shared-producer approval. Stop for independent review after validation.**

## Approved scope and current behavior

Wassim supplied the exact Notion item:

> Mission abort: robot-sim can simulate a breakdown (battery < 5%) → MissionAborted → re-assignment (max 2)

This is user-supplied source text; the live page itself remains inaccessible.
Wassim approved all breakdown/command/retry policies and explicitly authorized
independent simulator behavior while shared-contract approval is pending.
That approval supersedes the preflight policy stop below, while preserving the
frozen dispatch-service producer agreement and excluding C021/reassignment.

`SimulatedRobot` now latches disabled after the last successful cell changes
battery5→4, before completion or waiting promotion. Start/tick guard already-low
state, including empty work. The active and already accepted waiting missions
get immutable local failure records, distinct UUIDs, a single occurrence time,
original command/trace/correlation and explicit active/never-started detail.
The robot freezes its position/battery and retains history. Exact accepted
replays acknowledge without changing facts; conflicts reject. Unknown commands
for that robot roll back without changing history/sequence and use the existing
three-delivery/DLQ policy. Independent robots continue. Shutdown preserves these
facts in memory; process restart discards them and starts fresh at100.

No MissionAborted encoding, publisher, enable flag or outgoing retry worker is
introduced. Approved outgoing retry policy remains the target once producer
authority is agreed, not a claim of executed publication tests. Local stable
IDs/timestamps are retained for that later integration; they are not broker events.
C020 must remain in_progress: its persistent-event acceptance criterion is not
met. The assignment-acceptance gate and shared contracts remain unchanged.

Production change reach is just SimulatedRobot; existing facade/listener/publisher
APIs and constructors need no changes. Unit and real-broker fixtures cover the
independent slice, including explicit absence of unauthorized abort events.
The manual CLI fixture runs the packaged simulator with normal initial battery
and real one-second scheduling against its own disposable broker; it does not
start or modify development services.

## Baseline and source discrepancy

Created local `artemis/week2-c020` from `artemis/week2` at
`24c9a59f15f26a8e5fec1b5ba4bb75a683a030a9`. No tracked implementation changes
were present. Existing untracked harness/tool files are retained. PR #18 was read
only: open, ready for review, head `artemis/week2` at the same SHA, base `develop`.
Its metadata, branch and commits are unchanged by this preflight. The previous
handoff's `825dc94` publication snapshot is historical.

C020 is pending; its explicit prerequisites C004 and C006 are passed in the
Week 1 tracker. C016/C017 remain partial and C021 remains pending; starting this
explicitly requested feature does not complete or expand those features.

The supplied [Week 2 Notion page](https://app.notion.com/p/Week-2-The-saga-end-to-end-niches-pushed-to-their-best-Days-8-14-41a15435464e81ee8a71f41fb8252199#41a15435464e81629f66e75f082d1f6c)
could not be read: Notion connector reports object_not_found/access unavailable;
public web retrieval is inaccessible. Both browser tools lack their configured
Chrome executable. The local Week 2 tracker decomposes checklist item 6 into C020
and C021; this is available local planning evidence, not a fresh reading or an
exact quotation of the inaccessible Notion page. Confirm its Gueddes breakdown
line if it contains additional requirements.

**Producer conflict:** `contracts/src/main/avro/events/MissionAborted.avsc` says
`Producer: dispatch-service (robot fault, battery, operator)`; the frozen producer
table in `contracts/src/main/avro/README.md` agrees. C020 instead calls for
robot-sim to publish. AGENTS.md requires reporting conflicting sources before
implementation. No schema, producer table or shared API will be silently changed.

## Existing behavior verified in source

- `SimulatedRobot` starts at battery 100, spends 1 per successfully published
  movement cell and currently continues through zero. Each robot serializes
  acceptance, movement and telemetry I/O on its own monitor.
- There is one active and one waiting command. Acceptance commits the incoming
  JMS transaction before execution completes. Exact accepted replays are no-ops;
  conflicting payloads and unknown stale sequences reject. Full slots roll back
  without advancing sequence/history. State and history are process memory only.
- Failed telemetry leaves the cell unadvanced; retries wait 1/2/4/8 seconds,
  capped at 8, indefinitely. No catch-up movement follows slow publication.
  Independent robot workers remain available.
- Existing JMS configuration uses persistent, locally transacted publication.
  AvroJmsMessages supplies single-object encoding and eventType. Preserve frozen
  RobotTelemetry v1, selectors, trace/correlation conventions and HA client URL.
- MissionAborted fields are eventId (UUID), occurredAt (UTC timestamp-millis),
  orderId, robotId, missionId, reason and nullable detail. LOW_BATTERY is already
  a permitted reason. No sequence, command acceptance or cancellation field exists.
- Events use multicast `doserunner.events`. Existing order/custody queues have no
  broker filter, but their application handling must not be inferred from that.
  The dispatch queue filter accepts only OrderValidated and DispatchDecision;
  it intentionally does not receive aborts today. Changing that is C021 scope.

## Approval decisions

These preflight recommendations were subsequently approved by Wassim, except
producer-role permission remains explicitly pending shared-owner agreement.
Publication/retry rows describe the deferred target; no producer exception exists.

| Decision | Recommendation | Alternative / consequence |
| --- | --- | --- |
| Producer authority | Confirm with the shared-contract owner that robot-sim may directly publish the existing MissionAborted on doserunner.events, with unchanged schema bytes. Record the producer-role exception explicitly. | Keep dispatch as sole producer: requires an agreed fault-reporting seam and changed C020 ownership/scope; do not invent a new event, overload v1 telemetry or begin C021. User approval alone does not demonstrate team agreement. |
| Trigger and precedence | After a successful movement telemetry send, commit that cell/battery in memory, then if battery <5 immediately latch disabled before completion or waiting promotion. 5 is healthy; 5→4 is the last cell. Breakdown wins even on the route's last cell. Also guard start/tick when already below 5, including empty routes, without moving. | Check projected battery before the cell: stops at battery 5 and never exposes an actual below-5 cell, which changes the intended trigger model. |
| Disabled lifetime | Disable only the affected robot until process restart. Freeze its last position/battery, cancel movement and waiting promotion, retain replay history, log the breakdown and expose disabled state through the existing internal snapshot. No repair/charging endpoint or database. | Automatic reactivation/recharge introduces a new policy and recovery path outside C020. Restart still resets all simulator state and is not safe mission recovery. |
| Already accepted waiting work | Record a distinct LOW_BATTERY abort for the active mission and the already accepted waiting mission, using each command's own order/mission/trace/correlation and explicit detail that waiting work never started. Clear execution slots only after retaining both pending facts/history. Never reset position to pharmacy for the waiting work. | Keep waiting work frozen for operator reconciliation instead of emitting an abort for an unstarted mission. Silent loss or automatic continuation is unacceptable. This mission-level meaning needs owner agreement. |
| Subsequent commands | Exact prior accepted replays remain acknowledged no-ops even while disabled; conflicts remain errors. A valid unknown command targeting the disabled robot rejects before modifying history/sequence, rolls back, and follows unchanged C004 deliveries 1/2/3→DLQ. It creates no abort because it was never accepted. | Acknowledge and abort every new command would require recording arbitrarily many new publication intents while disabled and extends mission-failure semantics. Leaving commands indefinitely queued needs a different consumer policy. |
| Abort identity/retry boundary | At breakdown retain an immutable encoded abort and metadata per affected mission: one UUID/eventId and occurredAt allocated once. Retry those same bytes/headers, with the existing capped 1/2/4/8-second backoff and no attempt limit; retire only after confirmed JMS commit. Use the existing Artemis duplicate-ID convention with stable event identity as supplementary protection. Retain mission history after send. | Durable crash recovery needs storage and a coordinated lifecycle; do not add it to this no-database simulator. Broker deduplication is finite, so consumers still deduplicate eventId. |
| Low-battery demonstration | Keep production initial battery 100 and add no control endpoint/configuration. Use deterministic manual-clock preconditioning in unit/integration fixtures. For the packaged manual demo use real one-second movement to deplete battery naturally, then demonstrate active/waiting aborts, replay and another robot's movement on isolated infrastructure. | A production low-battery override adds configuration and risks accidental low-battery startup; unnecessary for this slice. |

Publication failure must never re-enable movement, promote waiting work, recreate
events or block another robot's worker. Attempt pending aborts in deterministic
active-then-waiting order. Do not perform abort publication from the incoming
command listener or tie its acknowledgment to the outgoing event transaction.
When the last cell's telemetry send fails, preserve existing pause/retry semantics;
the cell/battery transition and breakdown occur only once that publication succeeds.

Persistent JMS messages survive broker retention/recovery after commit; pending
abort intents, disabled status and deduplication history do not survive simulator
restart. A process crash can lose an unsent abort or an acknowledged waiting
mission, and an uncertain broker commit can yield duplicate deliveries with the
same eventId. There is no atomic memory/JMS commit or exactly-once guarantee.

## Assignment-acceptance compatibility

Keep order-service's durable initial-dispatch winner unchanged. Dispatch must
still receive matching ACCEPTED before publishing MissionCommand. Simulator
acceptance is a separate in-memory receipt, not a DispatchDecision. MissionAborted
is a failure fact for received work, not a timeout rejection, a physical cancel
request or permission for a replacement candidate.

Do not emit DispatchDecision, synthesize timeout, release holds/stock, change the
initial winner, publish replacements or modify teammate code. Published/queued
commands remain beyond the initial gate's cancellation guarantee. A command
already queued for the disabled robot follows the subsequent-command policy.
Dispatch's persisted robot/mission status and fleet board do not become OFFLINE
or ABORTED through this publication alone; telemetry v1 cannot express that.
Durable abort consumption, exclusion and reassignment belong to C021. Existing
selection thresholds offer no substitute for that lifecycle integration.

## Smallest post-approval change and validation

Expected change reach:

1. `robot-sim/.../bo/SimulatedRobot.java`: disabled state, boundary/precedence,
   accepted-history and waiting policy, retained pending abort facts and retry state.
2. `robot-sim/.../facade/SimulationFleet.java`: wire abort publication through the
   existing independent workers; preserve lock ordering, shutdown and timing.
3. `robot-sim/.../messaging/`: a small abort publisher reusing AvroJmsMessages,
   existing persistent transacted JmsTemplate and frozen destination/header constants.
4. Existing fleet/listener/smoke tests and a broker-backed breakdown integration
   fixture. Replace the old zero-battery-continuation expectation with the approved
   below-5 rule; preserve and test restart-history limitations independently.
   Update constructors/callers only where required by publisher injection.
5. `robot-sim/README.md`, this runbook, C020-only Week 2 evidence, appended progress
   and refreshed handoff. Add only the minimum isolated manual demo tooling under
   allowed robot-sim/docs paths. No dependency or production broker/config change.

Tests must cover 5 vs4, final-cell precedence, already-low/empty work, no further
movement or waiting promotion, independent robots, duplicate/conflicting active
and waiting replays, disabled new-command rollback and actual three deliveries/DLQ,
stable abort bytes/identity/timestamp/metadata across repeated and ambiguous sends,
backoff and slow publication, shutdown and restart loss. Broker tests decode the
frozen event, check persistence and per-mission correlation, observe both affected
missions and prove duplicate logical identity. Use isolated observer queues without
changing production dispatch bindings. Preserve telemetry-v1 and HA tests.

After those checks: perform the packaged manual demo on isolated Artemis with
synthetic commands and a read-only event/telemetry observer; record commands,
timestamps, positions, event bytes/IDs and replay/independent-robot results. Keep
existing containers/volumes untouched and document cleanup. Run full Java25 Maven
verify with the existing wrapper/cache and required libsodium, then git diff --check
plus new-file whitespace checks. Report exact test counts, environment and limits.
Update only C020 evidence/status/notes and the local progress/handoff; stop for
independent review. No commit, push, merge, reassignment or PR18 edit.

## Preflight verification

Source inspection above is current; historical tracker tests are not a fresh
runtime result. A baseline run of existing C004/C006 suites was attempted in the
sandbox and failed because Testcontainers could not reach Docker, before C006 ran.
Log: `/tmp/c020-preflight-prerequisites.log`. An approved Docker-access rerun is
successful: NixOS OpenJDK25.0.4 / Maven wrapper3.9.16, real disposable
Artemis2.44.0 with project XML/startup wrapper. **44 tests passed**:32 Surefire
(SimulationFleetTest27, MissionCommandListenerTest2, RobotSimApplicationSmokeTest3)
and12 Failsafe (ArtemisBrokerIT5, RobotSimulationIT7), zero failures/errors/skips,
all8 selected reactor entries successful. Finished20:09:07+01:00 in58.890s.
Binding/authentication, three failed deliveries then DLQ, command/telemetry
targeting, movement/waiting/replay and readiness outage/recovery are exercised.
This verifies the existing prerequisites, not C020 behavior.

```sh
export JAVA_HOME=/run/current-system/sw/lib/openjdk
export MAVEN_USER_HOME=/tmp/doserunner-maven
rtk proxy repowise distill ./mvnw -B -ntp \
  -Dmaven.repo.local=/tmp/doserunner-maven/repository \
  -pl dispatch-service,robot-sim -am \
  -Dtest=SimulationFleetTest,MissionCommandListenerTest,RobotSimApplicationSmokeTest \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dit.test=ArtemisBrokerIT,RobotSimulationIT \
  -Dfailsafe.failIfNoSpecifiedTests=false verify
```

Log `/tmp/c020-preflight-prerequisites-approved.log`; independent XML counts
`/tmp/c020-preflight-counts.json`. At that preflight point there were no C020
runtime changes or C020 demonstration. This historical baseline is separate
from the subsequently approved implementation and validation below.

## Reproducing the independent slice

Run the focused command in `robot-sim/README.md`, then full verification:

```sh
export JAVA_HOME=/run/current-system/sw/lib/openjdk
export MAVEN_USER_HOME=/tmp/doserunner-maven
export JAVA_TOOL_OPTIONS=-Ddoserunner.sodium.lib=/nix/store/gaaqqkh7pvr85vh2vdclw8z2m4w1lq8q-libsodium-1.0.20/lib/libsodium.so
rtk proxy repowise distill ./mvnw -B -ntp \
  -Dmaven.repo.local=/tmp/doserunner-maven/repository clean verify
```

The CLI demonstration is compiled as test tooling but is never run by Maven.
After verification, run this from the repository root with Docker access. It
creates its own Artemis container and launches the built simulator as a child
JVM. It uses no development broker, database or low-battery override. Allow about
two minutes for normal scheduling to emit96 movement cells. Do not run a clean
build concurrently with this command, since it uses the current target artifacts.

```sh
rtk proxy python3 - <<'PY'
from datetime import datetime, timezone
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET

repo = Path.cwd()
report = repo / "robot-sim/target/failsafe-reports/TEST-tn.rnu.eniso.doserunner.robotsim.RobotBreakdownIT.xml"
classpath = ET.parse(report).getroot().find(
    './properties/property[@name="surefire.test.class.path"]'
).get("value")
evidence = "/tmp/c020-manual-" + datetime.now(timezone.utc).strftime("%Y%m%d-%H%M%S")
subprocess.run([
    "/run/current-system/sw/lib/openjdk/bin/java",
    "-Dbroker.configuration=" + str(repo / "deploy/artemis/broker.xml"),
    "-Dbroker.startup=" + str(repo / "deploy/artemis/start-broker.sh"),
    "-cp", classpath,
    "tn.rnu.eniso.doserunner.robotsim.RobotBreakdownDemo",
    str(repo / "robot-sim/target/robot-sim-0.1.0-SNAPSHOT.jar"), evidence,
], check=True)
print(evidence)
PY
```

Success requires cell95/battery5 then cell96/battery4; no cell97 or waiting
movement; exactly two correlated local aborts with no completion logs for those
missions; active/waiting replay acknowledgments; three disabled-command failures
then one DLQ message; another robot moves after breakdown; and no outgoing
MissionAborted. `result.txt` records PASS only after these assertions. The driver
stops the child JVM in finally and closes its disposable container; `shutdown.txt`
and `broker.log` retain diagnostics. Inspect them on any failure. It refuses an
existing evidence directory and never deletes existing evidence or user volumes.

The executed run uses a copied runtime under `/tmp/c020-demo-runtime` so it can
run independently of a concurrent clean build. Its exact argument array is
`command.json`, and `input-hashes.json` ties the packaged JAR and fixture source
to the validated slice. This isolated demonstration proves simulator behavior
after receiving synthetic commands; it is not a joint assignment/saga or HA
failover demonstration. No shared contract, gate, broker filter or teammate
implementation is changed by it.

## Executed independent-slice evidence

- Focused final Java25.0.4 / Maven3.9.16 verification passed46 tests:38 Surefire
  and8 Failsafe, zero failures/errors/skips. Includes6 new deterministic boundary,
  waiting/replay, low-state and failed/slow-telemetry cases plus1 new real Artemis
  breakdown/replay/disabled-command-DLQ/no-unauthorized-event test. Existing
  simulator movement/readiness tests remain green. All4 selected reactor entries
  succeeded. Log `/tmp/c020-focused-final.log`; counts/XML snapshots
  `/tmp/c020-focused-final-counts.json` and `/tmp/c020-focused-final-reports/`.
- CLI packaged demonstration **PASS**,2026-12-04T19:28:15Z–19:30:11Z (116.4s).
  Evidence `/tmp/c020-manual-20261204-final/`, driver log
  `/tmp/c020-manual-final.log`. Normal one-second scheduling emitted95 at battery5
  then96 at battery4; no97/waiting movement, exactly2 local abort records,
  active/waiting replay acknowledgments,3 disabled-command failures and DLQ,
  R-02 movement after breakdown and zero outgoing aborts. JVM PID504431, stopped
  in finally (`simulatorAlive=false`, exit143 after requested SIGTERM). Its
  disposable broker was closed by Testcontainers. Raw telemetry, command bodies,
  trace/correlation, local abort IDs/timestamp and broker/robot logs are retained.
- First full attempt reached robot-sim test compilation, then failed on the new
  demo's ambiguous wildcard JMS import of IllegalStateException. Corrected the
  import; the final focused run compiles the complete demo. Failed attempt kept
  in `/tmp/c020-full-verify.log`. Final full reactor result is recorded separately.
- Final full clean Java25.0.4 / Maven3.9.16 reactor **PASS**:547 executed tests,
  400 Surefire+147 Failsafe across76 fresh XML suites, zero failures/errors/skips,
  all12 reactor entries successful. Finished20:34:18+01:00 in6m43s with real
  libsodium and isolated PostgreSQL/Artemis, including existing HA integration
  suites. Log `/tmp/c020-full-verify-final.log`; independently counted XML/results
  `/tmp/c020-full-final-counts.json` and `/tmp/c020-full-final-reports/`.
  Focused46 overlap this total; do not sum them. Standalone Java11/ROS, a new
  manual HA kill and hosted CI were not rerun. No independent review is claimed.
- Initial demo setup failed before a broker/JVM was created because concurrent
  clean removed two reactor JAR references from its copied classpath. Extracted
  the matching commons/contracts JARs from the copied executable JAR. A subsequent
  refusal to overwrite the initial evidence directory also created no resources;
  the successful run uses a new directory. `/tmp/c020-manual.log` retains the
  initial classpath failure; these are setup failures, not breakdown results.

All demonstrations and tests above concern the independent simulator slice.
Persistent MissionAborted publication, outgoing retry/ambiguous-commit proof and
shared producer approval remain outstanding; C020 cannot be marked passed.
