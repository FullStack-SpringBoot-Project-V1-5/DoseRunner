# Week 2 integration corrections and timeout decision batch

2026-12-03. Scope explicitly authorized by Wassim: C015 Compose connectivity;
C006/C007/C008/C018/C019 telemetry builder compatibility; C014 comment removal;
C014/C005 race analysis only. C020 stays pending and is not started.

Subsequent direction on 2026-12-03: Wassim approved order-service authority and
durable assignment gating. The concrete proposed protocol and exact branch
changes are in [C014_C005_ASSIGNMENT_ACCEPTANCE_PROTOCOL.md](C014_C005_ASSIGNMENT_ACCEPTANCE_PROTOCOL.md).
Wassim subsequently reported Chbel's agreement and authorized implementation.
The dispatch-side gate and local shared-contract prerequisite are now being
verified; Chbel's saga code is untouched. See [DISPATCH_ACCEPTANCE.md](DISPATCH_ACCEPTANCE.md)
for current behavior and integration/rollout limits.

## Sources and implemented corrections

Inspected local artemis/week2 at 13245cc65a21cf9ee9b47da09578cec500ef02c3 and
Chbel's [PR #17](https://github.com/FullStack-SpringBoot-Project-V1-5/DoseRunner/pull/17)
at e1be5676e6af63c25f9636222a6b328154ae8fb2. PR #17 retains telemetry v1;
its v2 is a test fixture. The Week 2 planning source linked in
feature_list_week2.json was unavailable through Notion (404) and web retrieval.
The existing user-pasted planning decomposition in that tracker is the available
planning record; no live Notion verification is claimed.

Compose now sets dispatch DISPATCH_GRPC_ADDRESS=0.0.0.0 and order-service
DOSERUNNER_ORDER_FLEET_HOST=dispatch-service. Port 9090 remains internal to the
Compose network. The application's loopback default is preserved. PR #17 supplies
the order client; this checkout does not contain it, so rendered configuration
is verified separately from joint client connectivity.

Telemetry creation uses generated Avro builders in simulator, dispatch tests,
RobotLink, Java 11 probes and examples. The null-id facade regression builds a
valid record then sets its ID to null, preserving validation at the facade boundary.
No generated sources or production schemas change. The test-only v2 fixture is
copied verbatim from PR #17's contracts/src/test/resources/evolution/RobotTelemetry-v2.avsc.
It supplies UNKNOWN/null defaults and does not promote v2. Java 25 codec tests
and the Java 11 runtime probe exercise single-object v1/v2 decoding in both
directions with explicit writer-schema registration. A fresh v1 codec rejects
unregistered v2 bytes: schema compatibility alone does not provide fingerprint
discovery. Production mixed-version rollout still needs an agreed schema registry
or packaged historical writer schemas; no production registration is added here.

Only the prohibited comment is removed from order-service DispatchTimeoutStore;
SQL, stable event identity/payload, deadline, locking and relay behavior remain intact.
HA configuration, C019 manual lifecycle protections and broker state are preserved.

## Current race: observed code, not a proposed policy

The dispatch events queue filters only OrderValidated. OrderValidatedFacade locks
its message store, assigns a mission and stages the RobotAssigned/MissionCommand
pair atomically in PostgreSQL. Publication happens later, with separate DB/JMS
commit boundaries. There is no timeout tombstone or robot cancellation command.
Simulator acceptance and replay history are volatile; changing a DB mission
status cannot recall a queued or executing command.

PR #17's SagaBO ignores DispatchTimedOut once ASSIGNED/PICKED_UP/DELIVERED and
ignores RobotAssigned after MANUAL_DELIVERY. Its stock release and terminal state
therefore do not prevent the independently issued robot command from executing.
No unconditional timeout cancellation is safe: it could stop a mission whose
assignment the order-service already accepted.

## Original decision batch (authority and gating subsequently approved)

This historical batch records the alternatives originally presented. Order-service
authority and gating were subsequently approved by Wassim. Use the protocol linked
above for the current proposal; shared-contract/owner agreement is still pending.

| Decision | Options and recommendation | Consequence |
|---|---|---|
| Authoritative winner | **Recommend order-service's serialized order-state transaction** choosing accepted assignment versus timeout. Alternative: dispatch owns a durable assignment/deadline arbitration record and order-service waits for its result. | Order ownership matches stock compensation and existing saga, but requires a confirmed assignment outcome before dispatch can release a physical command. Dispatch authority would require changing Chbel's timeout transition. Neither can be guaranteed by independent local timestamps alone. |
| Timeout before assignment | Recommend a durable timeout/rejection outcome keyed by order and validation lifecycle, preventing future assignment/publication for that lifecycle. Alternative: deadline checks alone. | Tombstones survive restart/replay; deadline-only checks cannot establish what order-service actually accepted. Agree outcome transport and retention before coding. |
| Assignment committed, publication delayed | Recommend treating local dispatch assignment as provisional until order-service accepts it; publish/release the physical command only after that durable acceptance. If order has timed out, discard the unsent command and release only that mission's reservation. | Current paired publication needs redesign; not implementable by a simple listener guard. Alternative dispatch-commit-wins requires order-service to consult dispatch before releasing stock, adding an availability dependency. |
| Command queued | Recommend preventing this case with the acceptance gate for future commands. For commands already published under the old flow, choose explicit reconciliation or an agreed cancellation protocol. | JMS queue removal/TTL is insufficient once delivery starts. Migration policy for existing pending commands is required. No queue purge is proposed. |
| Command already executing | Recommend defining a separate physical stop/acknowledgment protocol with robot owner before claiming cancellation. Alternative: permit movement but prevent pickup, with operator reconciliation. | A database ABORTED flag cannot stop hardware. Do not free a robot for reassignment until its physical outcome is known. Contract and simulator/RobotLink changes require separate approval. |
| Duplicate timeout/validation | Recommend durable event deduplication plus one terminal outcome per validation lifecycle; identical replays retain the first outcome/bytes; conflicting identity reuse is rejected. | A new event UUID must not resurrect a timed-out order. Agree whether revalidation is forbidden or carries a distinct lifecycle identity; current orderId alone is not a new lifecycle contract. |
| Successful assignment before timeout | Recommend retaining an order-service-accepted assignment; scheduled timeout becomes a durable no-op, matching PR #17. | Do not cancel every mission on receipt of the scheduled timeout. A local dispatch commit without order-service acceptance is covered by the delayed-publication decision. |

Authority and acceptance-gate direction are now approved. Current scope prevents
future unaccepted commands; no physical cancellation contract is authorized.
Agree the proposed event/saga shape with Chbel and any affected contract owners
before implementation.
Do not borrow MissionAborted as a cancellation request: its current semantics are
an outcome, not an instruction to a robot. No race or cancellation policy is
implemented in this increment.

## Required acceptance after policy approval

Use real PostgreSQL/Artemis interleavings with latches, not only elapsed sleeps:
timeout first; assignment commit with blocked relay; queued and active command;
both event replays and conflicting IDs; restart between outcome and publication;
assignment accepted before timeout. Assert order state, stock effect exactly once,
mission/robot reservation, outbox bytes and whether the robot actually moves.
Retain existing C005/C014 retry and C018/C019 HA guarantees. Joint I4 and timeout
demonstrations remain pending; current build success cannot close C014/C015.

## Verification of the straightforward fixes

NixOS OpenJDK 25.0.4, wrapper Maven 3.9.16, cache
/tmp/doserunner-maven/repository. Every Maven command below ran through
`rtk proxy` with `repowise distill`, outside the sandbox for Docker access.
Existing services/databases were not used as test fixtures.

```sh
export JAVA_HOME=/run/current-system/sw/lib/openjdk
export MAVEN_USER_HOME=/tmp/doserunner-maven
rtk proxy repowise distill ./mvnw -B -ntp \
  -Dmaven.repo.local=/tmp/doserunner-maven/repository \
  -pl dispatch-service,robot-sim,order-service -am \
  -Dtest=RobotTelemetryFacadeTest,RobotTelemetryListenerTest,SimulationFleetTest,RobotLinkEncodingTest \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dit.test=FleetBoardIT,RobotSimulationIT,ArtemisHaIT,DispatchTimeoutIT \
  -Dfailsafe.failIfNoSpecifiedTests=false verify
rtk proxy repowise distill ./mvnw -B -ntp \
  -Dmaven.repo.local=/tmp/doserunner-maven/repository \
  -f robot-sim/robot-link/pom.xml verify
export JAVA_TOOL_OPTIONS=-Ddoserunner.sodium.lib=/nix/store/gaaqqkh7pvr85vh2vdclw8z2m4w1lq8q-libsodium-1.0.20/lib/libsodium.so
rtk proxy repowise distill ./mvnw -B -ntp \
  -Dmaven.repo.local=/tmp/doserunner-maven/repository clean verify
```

Focused: 62 tests (41 Surefire + 21 Failsafe), zero failures/errors/skips;
/tmp/week2-integration-focused.log and /tmp/week2-focused-counts.json, with XML
snapshots in /tmp/week2-focused-reports. Real PostgreSQL/Artemis tests retain
timeout outbox retry/identity behavior, telemetry persistence and simulator motion.

Full clean reactor: 512 tests (391 Surefire + 121 Failsafe), 71 XML suites and
all 12 reactor entries successful; zero failures/errors/skips. Finished
2026-12-03T12:07:43+01:00 in 6m22s. Counts checked against testcase elements and
archived in /tmp/week2-full-counts.json and /tmp/week2-full-reports;
log /tmp/week2-full-verify.log. Focused tests overlap the full run and are not
additional independent coverage. Required real libsodium checks ran in this build.

Standalone RobotLink: 19 integration tests, zero failures/errors/skips;
/tmp/week2-java11-final.log and /tmp/week2-java11-reports. Handoff bytecode remains
release 11, no Spring runtime. Actual Temurin 11.0.33 containers emitted
JAVA11_TELEMETRY_V1_V2_OK for both ordinary and synchronized HA connections,
JAVA11_LINK_OK, JAVA11_HA_SETTINGS_OK (Artemis client 2.38.0), and JAVA11_EXAMPLE_OK.
Two earlier attempts failed because the new decoder probe ran before AvroTrust
was installed; the probe now installs the existing narrow contract trust policy.
Those failed attempts are not counted as passes.

Default and HA Compose render checks verified both environment values;
deploy/compose/check-ha.py passed unchanged. C019 retained 38 Python safety tests
and seven separately compiled Java deadline/receive checks, all passed;
/tmp/week2-c019-safety.log and /tmp/week2-c019-java-safety.log. No live C019
primary kill or manual failback was repeated. Existing historical C018/C019
manual evidence is retained, not reattributed to this revision. Current joint
I4/timeout behavior and production mixed-schema discovery remain unverified.

Final read-only Docker inventory retained all 67 pre-existing container identities
and all 33 volumes, with no additions remaining. No development service was
started, stopped or reset by this increment. No hosted CI, independent review,
commit, push, PR publication or merge is claimed.
