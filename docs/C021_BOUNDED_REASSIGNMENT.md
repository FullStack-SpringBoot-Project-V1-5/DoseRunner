# C021 — Mission abort handling and bounded reassignment

## Policy and ownership

2026-12-18: Wassim authorized C021 implementation after inspecting Chbel PR19,
`cc4a8d5280e772245eda28d340c051731b1ad824`. Two replacements after the initial
accepted assignment; pre-pickup only. Order-service remains authoritative for
pickup, stock, terminal state and each fresh 120-second timeout. No new Avro event
or schema. LOW_BATTERY, ROBOT_FAULT and PATH_BLOCKED permit a proposal; operator
cancel and unknown reasons do not. Post-pickup proposals cannot release a command
because order-service rejects them. No medication transfer or physical recovery
from a failed robot is implemented.

The route retains the existing pharmacy-to-destination convention, compartment
mapping and planner. Replacement is for medication still at the pharmacy. A
post-pickup abort requires manual delivery and retains consumed stock, per PR19.
This does not claim a new robot-to-pharmacy navigation leg or custody transfer.

On a bound active abort, dispatch atomically marks the mission ABORTED, the robot
OFFLINE, suppresses its command and retains recovery intent plus trace. Telemetry
updates measured fields only and cannot make the robot eligible again. Restart
does not clear OFFLINE; repair/re-enablement needs an explicit operator action
outside this feature. Distinct accepted waiting missions are handled separately.
Exact duplicate IDs compare payload hashes; stale aborts cannot open a new attempt.

The abort transaction commits durable recovery intent even when no replacement is
available. A subsequent transaction commits the replacement mission and outbox
together; routing/publication staging failure rolls that transaction back and keeps
the intent. Recovery uses the existing global message lock followed by fleet locking, strategy,
reservation exclusions, mission constraints, sequence allocation and outbox. Each
replacement has a new mission UUID. At most three mission generations are created;
re-proposals retain the same mission and do not consume another replacement.
No capacity keeps intent pending for retry; the authoritative order-service timeout
stops recovery and suppresses/releases the provisional candidate. Exhaustion is
compensated by order-service consuming the original third abort, without a new
notification event or a competing dispatch timeout producer.

## Approved ordering-race policy

The two services can observe an abort at different times. A proposal reaching
order-service before the abort receives a durable OTHER_ASSIGNMENT_ACCEPTED
rejection. Transport replay of that proposal replays its rejection forever.
Wassim explicitly approved a fresh proposal after this explicit rejection, using
the same replacement mission. Each proposal's encoded bytes and event ID are
retained in dispatch_proposal_history. Fresh proposals have a stable duplicate ID suffixed by their event UUID; initial
assignment and command duplicate IDs keep the existing format. Transport retries keep the exact current
proposal; historical decisions cannot release a command for a superseded proposal.
A new proposal is allowed only with a known accepted, locally aborted predecessor.
The exact ACCEPTED for the current proposal still gates MissionCommand.

An unrelated concurrent-candidate rejection is acknowledged only when a known
accepted winner has both a different mission and a different causation event.
REPLACEMENT_LIMIT_REACHED is recognized as a terminal rejection.

## Migration and limits

V5 preserves V1–V4 bytes, existing outcome identities and acceptance foreign keys.
Outcomes become historical per decision; current outcome is the last retained row.
The unique initial-publication index is removed for explicit recovery; implicit
assignment after terminal history remains forbidden in DispatchFacade.assign.
Validation payload is retained for new assignments. Legacy assignments without
that payload remain pending for reconciliation and are excluded from automatic
recovery, so they do not block newer orders. No database/volume reset is needed.
Pending state is durable in dispatch; simulator pending abort publication remains
memory-only as documented for C020. There is no crash-proof simulator claim.

## Acceptance verification

- Focused first run: DispatchFacadeTest6, DispatchMessagingIT27,
  DispatchAcceptanceMigrationIT1: 34 passed, real PostgreSQL/Artemis.
  `/tmp/c021-20261218/focused-reports/`. Later broker/concurrency and legacy-row
  cases are included in the final full run; they are not part of that focused result.
- New tests cover two replacements, immutable fresh proposals after explicit
  rejection, delayed old acceptance, duplicate/stale aborts, no capacity plus
  authoritative timeout, wrong binding and routing rollback. Broker abort and
  concurrent duplicate recovery test verifies a single replacement. Legacy rows
  without validation payload do not block current orders.
- Full Java25 clean verify: PASS568 =409 Surefire +159 Failsafe, 77 XML suites,
  zero failures/errors/skips, all12 reactor entries successful. The six new
  dispatch integration cases also execute under the existing load-aware subclass.
  `/tmp/c021-20261218/full-verify.log`, `full-counts.json`, `full-reports/`.
  Earlier runs stopped on migration inventory and single/HA queue-filter assertions;
  those assertions now reflect V5 and MissionAborted routing. Final production/test
  production/normal test hashes match `final-inputs.json`; the separate joint
  fixture was expanded afterward and has its own joint input manifest.
- Joint pinned-source fixture: PASS16 (C021SagaIT2 + DispatchArbitrationIT14),
  zero failures/errors/skips. `/tmp/c021-20261218-joint-final/` retains inputs,
  logs, result and XML reports. Both service implementations run against separate
  PostgreSQL databases and real Artemis. Two replacements then exhaustion restore
  reserved stock once; post-pickup abort keeps consumed stock and never releases
  a replacement command. Teammate production bytes are unchanged. The fixture uses
  current compiled dispatch classes and synthetic aborts; it does not repeat C020's
  natural-depletion demonstration or claim a live teammate-attended session.
  PR19 later advanced to7ac1d23 with test/docs-only changes; order-service production
  source remains identical to the pinned cc4a8d5 archive.
- Independent Codex review on 2026-12-18: APPROVE, no actionable introduced correctness bugs.
  Retained test reports and source manifests were checked; tests were not rerun during review.
  Hosted CI and live teammate attendance remain unverified.

Commands (from repository root, Java25):

```sh
rtk proxy env JAVA_HOME=/run/current-system/sw/lib/openjdk MAVEN_USER_HOME=/tmp/doserunner-maven \
  JAVA_TOOL_OPTIONS=-Ddoserunner.sodium.lib=/nix/store/gaaqqkh7pvr85vh2vdclw8z2m4w1lq8q-libsodium-1.0.20/lib/libsodium.so \
  repowise distill ./mvnw -B -ntp -Dmaven.repo.local=/tmp/doserunner-maven/repository clean verify
rtk proxy gh api repos/FullStack-SpringBoot-Project-V1-5/DoseRunner/tarball/cc4a8d5280e772245eda28d340c051731b1ad824 > /tmp/c021-chbel.tar.gz
rtk proxy python3 dispatch-service/src/test/joint/run-joint.py \
  --archive /tmp/c021-chbel.tar.gz --evidence /tmp/c021-joint-new
rtk proxy git diff --check
```

## Acceptance mapping and review boundary

| Criterion | Evidence |
| --- | --- |
| Abort once; duplicate/stale events create no extra replacement | DispatchMessagingIT and inherited LoadAwareMessagingIT duplicate/concurrent broker cases; joint duplicate abort publication |
| Failed robot excluded; existing locking and active-mission constraints | OFFLINE assertions under both strategies; concurrent recovery creates one mission; existing fleet/HA regression suites pass |
| Durable maximum two replacements after initial acceptance | PostgreSQL-backed three-mission loop under both strategies; joint saga/dispatch pipeline exhausts after exactly three accepted missions |
| No capacity and exhaustion have explicit authoritative outcome | Durable pending recovery plus order-service timeout; local timeout test; joint exhaustion restores stock once |
| Route/custody, sequence and correlation preserved | Existing pharmacy route/compartment convention; immutable staged command and per-robot sequence; publisher metadata tests; post-pickup joint test keeps stock consumed and blocks command |

C021 has passed technical acceptance and independent Codex review. Wassim authorized
publication on 2026-12-18. Publish the reviewed dispatch implementation, migration,
broker filter, tests and this runbook on artemis/week2-c020; PR18 remains unchanged.
Local tracker statuses are unchanged. The complete deployed flow still depends on
Chbel PR19 and the existing prerequisite review/merge gates. No hosted CI, deployment
or live teammate session is claimed, and no merge is authorized.
