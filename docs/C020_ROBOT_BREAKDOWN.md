# C020 — Robot-sim breakdown and MissionAborted event publication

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
