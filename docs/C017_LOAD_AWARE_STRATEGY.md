# C017 — LoadAwareStrategy v2 plugin and environment-based selection

Status: **in_progress — approved conservative partial implementation**.
User approved decisions 2–5 and the conservative decision 1 on 2026-12-01.
True queue-sensitive ranking remains outstanding; this does not establish full
Notion coverage. Verification results are recorded below when completed.
Inspected on 2026-12-01 on `artemis/week2`, HEAD/upstream reference
`462de435cf1ebcb217dfd658ad9e8373b1662923`. No fetch or branch/history operation.
C002/C003 prerequisites are passed in the separate Week 1 tracker. Partial C016
remains in_progress with its approved preparation and outstanding integration intact.
The preflight below records the original evidence and decision batch. The user
subsequently approved the conservative option, SPI extraction and root POM scope.
The alternative true queue formula remains unapproved/unimplemented.

## Implemented runtime contract

- `dispatch-strategy-spi/` is a plain Java 25 library with DispatchStrategy,
  RobotCandidate and RobotStatus in their original packages. The record shape,
  enum values and original select signature are unchanged. No Spring/JPA/Avro
  dependency is added to the SPI. NearestIdleRobotStrategy remains in dispatch.
- The additive workload-aware select overload accepts `Map<String, Long>`;
  its default implementation delegates to the old method. The default
  `requiresWorkload()` capability is false, so old/v1 providers perform **no new
  database read**. V2 returns true, requires real counts and rejects a direct old
  select call without that context. This small capability preserves v1's database
  behavior as well as its ranking.
- `MissionRepository.outstandingCounts()` uses one PostgreSQL LEFT JOIN aggregate
  over robots and ASSIGNED missions, yielding actual zero counts as well as
  positive counts. The immutable snapshot is read in DispatchFacade's existing
  transaction, after writer fleet locks and history/hold checks. GetEta keeps its
  read-only/repeatable-read snapshot. No per-robot query, queue estimate or schema
  migration is introduced.
- `dispatch-strategy-v2/.../LoadAwareStrategy.java` excludes non-IDLE robots,
  battery <20 and any positive outstanding count. Missing/negative candidate
  counts fail explicitly. Eligible robots minimize
  `0.60 * (d / (d + 10.0)) + 0.40 * ((100 - battery) / 100.0)`;
  d is Manhattan distance using long arithmetic. Exact computed-score ties use
  lexicographic ID. Normalization is independent of fleet maxima and C016's map.
- DispatchConfiguration selects a fixed v1/v2 provider name through ServiceLoader.
  `DISPATCH_STRATEGY` defaults to v1 only when unset. Blank/unknown values and a
  missing selected provider fail application startup. There is no fallback or
  arbitrary provider-name input. Before ServiceLoader discovery, the selector
  enumerates the selected provider's class resources with the same context
  classloader and rejects multiple distinct origin URLs, including Boot nested
  JARs. Repeated references to the same URL count once. It then requires exactly
  one matching discovered provider and propagates malformed-provider failures.
- The dependency graph is dispatch-service -> v2 -> spi, plus dispatch-service ->
  spi. V2 is a separate plain JAR with its own META-INF/services descriptor,
  nested under BOOT-INF/lib in the executable application. No duplicated SPI
  classes, Boot repackage of v2, external loader path or Dockerfile change.
  Both implementations ship together; separate deployments choose by environment.

C005 still checks receipt hashes and mission publications before new selection or
publication work. ReserveRobot still returns committed hold replies before new
selection; count-read failures cannot invalidate those replies. Ordered fleet
locks, outbox coordination order, transaction boundaries, expiry and hold
consumption are unchanged. No command bytes are regenerated on replay. Existing
route-failure rollback still applies. V1 can still select an IDLE robot despite
inconsistent ASSIGNED history, as before; only v2 adds the outstanding-work guard.

There is no new mission completion feedback or BUSY release. Real ASSIGNED counts
can remain positive after physical simulator completion. Their use here is a
conservative safety guard, not an estimate of waiting-command depth. The map and
NativeRoutePlanner remain inactive pending the existing C016 integration work.

## Historical preflight baseline

- `dispatch-service/.../bo/DispatchStrategy.java:7` exposes only
  `select(Collection<RobotCandidate>, int pickupX, int pickupY)`.
  `bo/RobotCandidate.java:7` carries id, x, y, battery and RobotStatus, with no load.
- `bo/NearestIdleRobotStrategy.java:12` selects IDLE, battery >=20%, minimum
  Manhattan distance to pickup, then lexicographic robot ID. Long arithmetic
  handles the currently supported nonnegative integer coordinates.
- `config/DispatchConfiguration.java:14` discovers providers through ServiceLoader
  but explicitly chooses NearestIdleRobotStrategy. Its service descriptor is
  `dispatch-service/src/main/resources/META-INF/services/tn.rnu.eniso.doserunner.dispatch.bo.DispatchStrategy`.
- `dispatch-strategy-v2/` contains only a POM and package-info.java. It has no
  provider, service descriptor, SPI dependency or tests. Its package comment is
  aspirational. The parent already lists the module and manages its version.
- `DispatchFacade.java:58` locks/refreshes the fleet, checks history/holds, then
  selects. `:86` GetEta is read-only/repeatable-read; `:98` ReserveRobot uses the
  same fleet locks as assignment. Active foreign holds exclude capacity; own
  matching holds constrain assignment. Holds create no mission or command.
- `OrderValidatedFacade.java:50` checks inbox hashes before assignment; `:58`
  creates route/publication bytes only when a mission lacks an outbox pair.
  Existing receipt/publication bytes and reservation replies must stay immutable.

Java paths above are relative to
`dispatch-service/src/main/java/tn/rnu/eniso/doserunner/dispatch/`.

## Workload evidence and acceptance gap

The fleet database can supply a real per-robot count of `ASSIGNED` missions.
`dao/MissionRepository.java` currently has no aggregate count query, but the
existing missions table has robot_id and status. This is **outstanding assigned
work**, including execution; it is not waiting-command queue depth.

No dispatch-supported waiting queue, queue capacity or execution/completion
feedback contract exists. Frozen `contracts/src/main/avro/robot/RobotTelemetry.avsc`
contains only robotId, x, y and battery. `RobotTelemetryFacade.java:18` only updates
measured fields; arrival does not complete a mission or release BUSY. Therefore
ASSIGNED counts can remain outstanding after the simulator finishes physically.

`robot-sim/.../bo/SimulatedRobot.java:19` has one active and one volatile waiting
slot, but this internal state is not communicated to dispatch. Broker backlog or
outbox rows cannot establish robot execution backlog, including after delivery or
replay. Do not use them as queue depth, infer zero from IDLE, or invent test values
in production.

With BUSY excluded and one outstanding assignment allowed, every normally eligible
robot has zero outstanding work. A workload term cannot meaningfully rank those
robots. The Week 2 scope explicitly requests queued-workload selection; the current
system cannot demonstrate that as written without an approved interpretation or a
new queue contract. No acceptance criterion is changed by this preflight.

## Decision batch — conservative option approved

1. **Workload and eligibility (required scope decision).** Recommended safe slice:
   keep BUSY/OFFLINE ineligible, battery >=20 inclusive, and permit no additional
   mission while a robot has any ASSIGNED mission. Use actual database outstanding
   counts as a v2 eligibility guard, including inconsistent IDLE-with-ASSIGNED state.
   Active foreign holds remain excluded; the requesting order's own hold is not
   a queued mission. Do not count terminal missions or expired/consumed holds as
   outstanding work. Do not add mission lifecycle transitions, queueing or capacity.
   Approve this explicitly as the C017 interpretation, or keep C017 partial pending
   genuine queue-sensitive ranking. If actual waiting-depth scoring is required,
   stop for an owner-approved depth/capacity/completion contract instead.

2. **Score and ties.** For the conservative slice, minimize
   `0.60 * D + 0.40 * B`, where `d` is long Manhattan distance to pharmacy/pickup,
   `D = d / (d + 10.0)` and `B = (100 - battery) / 100.0`.
   This uses fixed normalization, independent of candidate order/fleet maxima and
   of the inactive C016 map. Ten cells is a proposed distance scale, not a frozen
   constant. Exact computed-score ties choose lexicographically smallest robot ID.
   Weights are fixed for this feature, with no extra tuning environment variables.
   Do not add a permanently zero workload score term. If a real queue contract is
   approved instead, a separate proposal is `0.50*D + 0.30*B + 0.20*Q`, with
   `Q = q / (q + 1.0)`; q semantics/capacity and BUSY eligibility must first be agreed.

3. **Backward-compatible SPI.** Preserve RobotCandidate's existing record shape
   and the existing three-argument select method. Add a default overload accepting
   `Map<String, Long> assignedMissionCounts`, delegating to the old method for
   existing/v1 providers. Dispatch supplies the complete immutable bulk-query
   snapshot inside the existing transaction, after fleet lock/history/hold checks
   for writers and in the existing repeatable-read snapshot for GetEta. Zero comes
   from the query, not an unknown-data default. V2 rejects absent/negative counts
   and fails explicitly if called through the old method without workload data;
   it never fabricates zero. V1 ignores the new context and keeps its selection
   policy. Preserve early idempotent returns before selection and workload reads.

4. **Maven/API packaging (explicit additional ownership approval).** Recommended:
   create `dispatch-strategy-spi/`, moving only DispatchStrategy, RobotCandidate
   and the plain RobotStatus enum while preserving all three fully qualified names.
   This keeps the enum used by JPA available without a persistence dependency in
   the SPI. Add the module and internal managed dependency to root `pom.xml`.
   Dispatch and v2 depend on the SPI; dispatch has a runtime dependency on v2.
   Thus `dispatch-service -> v2 -> spi` has no cycle. The v2 artifact is a plain
   Java 25 JAR with its own META-INF/services entry, shipped as a separate nested
   JAR under Boot's BOOT-INF/lib and also available as its standalone build artifact.
   Do not repackage v2 as a Boot application or duplicate SPI classes in it.
   These new-module/root-POM paths are outside C017's current allowed_paths and
   require explicit approval before editing. No commons/contracts/native change.

   Depending on dispatch-service's current main artifact would expose a Boot JAR
   with classes under BOOT-INF/classes, not a normal compile dependency. Adding a
   dispatch runtime dependency back to that plugin would also create a Maven
   cycle. A classified SPI JAR plus external loading is an alternative, but adds
   lifecycle/deployment complexity; it is not the recommended implementation.

5. **Environment and discovery.** Propose `DISPATCH_STRATEGY=v1|v2`, default v1
   only when unset. Blank/unknown values and an absent/duplicate selected provider
   fail startup with a clear configuration error; never silently fall back to v1.
   Select by a fixed version-to-provider-name mapping and ServiceLoader, avoiding
   classpath-order selection or arbitrary class-name configuration. Both providers
   can ship together while deployments select independently through environment.
   Separate-JAR means a distinct plugin artifact, not a hot-reload mechanism.
   No Dockerfile/Compose change is required for the nested-JAR approach: the normal
   Maven runtime dependency travels with the executable application. Actual Istio
   canary and container rollout remain outside C017.

## Verification plan for the approved partial implementation

- Add only the approved SPI packaging/context, bulk workload read, deterministic
  LoadAwareStrategy provider/service descriptor and environment selection. Update
  all three selection paths: direct/C005 assignment, GetEta and ReserveRobot.
- Preserve coordination-row -> ordered fleet-lock acquisition, refresh and facade
  transaction boundaries. Preserve no-capacity behavior, duplicate order/event
  identity, mission/BUSY atomicity, stored outbox bytes/sequences and stored
  reservation replies/expiry/conflicts. Missing workload must fail before writes
  commit. An own hold does not exempt an actually busy/assigned robot from checks.
- Unit tests: distance/battery trade-offs, normalization, threshold and extreme
  coordinates, score ties/input permutations, empty/ineligible fleet, inconsistent
  status/load, missing/negative counts and unchanged v1 semantics.
- Packaged tests: inspect the separate v2 JAR's descriptor and absence of copied
  SPI/Spring classes; discover both providers using built artifacts without test
  classpath fallback. Exercise the executable Boot JAR/nested dependencies in a
  fresh process for unset/v1/v2/invalid selection. Existing packaged-v1 test alone
  loads BOOT-INF/classes only and is insufficient to prove nested plugin loading.
  The inspected current Boot 4.1.2 JAR contains JarLauncher and PropertiesLauncher;
  no launcher modification or external loader path is needed for this proposal.
- Real isolated PostgreSQL/Artemis/gRPC tests for v2: aggregate workload/holds,
  assignment and reservation races, duplicate publication bytes and immutable
  reservation replies, rollback on selection/workload failure and route failure.
  Re-run existing v1 compatibility tests. No production test doubles.
- Smallest focused Java 25 Maven verify first, then full reactor verify with the
  existing required libsodium environment, and git diff --check. Record actual
  commands/counts and stop for independent review; do not publish.

## Historical preflight evidence and preserved scope

Source/POM/packaged-JAR inspection only; no Maven build or test executed. The
existing 84-focused/433-reactor evidence belongs to partial C016, not C017.
During preflight, only this proposed decision document and C017's local
tracker/progress/handoff records were changed. Week 1 tracker, C014/C015/C016 records, implementation,
contracts, native code and deployment configuration are preserved. No accepted
queue semantics, independent C017 review, hosted CI or integration success claimed.


## Current verification evidence — approved partial C017

Environment: NixOS OpenJDK 25.0.4, Maven wrapper 3.9.16, PostgreSQL 16.16 and
Artemis 2.44.0 Testcontainers; disposable services only. Existing development
services were neither rebuilt nor restarted. No new library version was added.

Commands run from the repository root:

```sh
rtk proxy env JAVA_HOME=/run/current-system/sw/lib/openjdk \
  MAVEN_USER_HOME=/tmp/doserunner-maven repowise distill ./mvnw -B -ntp \
  -Dmaven.repo.local=/tmp/doserunner-maven/repository \
  -pl dispatch-strategy-v2 -am -Dtest=LoadAwareStrategyTest \
  -Dsurefire.failIfNoSpecifiedTests=false clean test

rtk proxy env JAVA_HOME=/run/current-system/sw/lib/openjdk \
  MAVEN_USER_HOME=/tmp/doserunner-maven repowise distill ./mvnw -B -ntp \
  -Dmaven.repo.local=/tmp/doserunner-maven/repository -pl dispatch-service -am \
  -Dtest=LoadAwareStrategyTest,NearestIdleRobotStrategyTest,DispatchStrategyCompatibilityTest,DispatchConfigurationTest,DispatchFacadeTest,DispatchAssignmentTest,LoadAwareAssignmentTest,DispatchArchitectureTest \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dit.test=PackagedDispatchStrategyIT,PackagedStrategyStartupIT,FleetGrpcIT,LoadAwareFleetGrpcIT,DispatchMessagingIT,LoadAwareMessagingIT \
  -Dfailsafe.failIfNoSpecifiedTests=false clean verify

rtk proxy env JAVA_HOME=/run/current-system/sw/lib/openjdk \
  MAVEN_USER_HOME=/tmp/doserunner-maven repowise distill ./mvnw -B -ntp \
  -Dmaven.repo.local=/tmp/doserunner-maven/repository -pl dispatch-service -am \
  -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dit.test=PackagedDispatchStrategyIT,LoadAwareFleetGrpcIT \
  -Dfailsafe.failIfNoSpecifiedTests=false verify

rtk proxy env JAVA_HOME=/run/current-system/sw/lib/openjdk \
  MAVEN_USER_HOME=/tmp/doserunner-maven DOSERUNNER_NATIVE_REQUIRED=true \
  JAVA_TOOL_OPTIONS=-Ddoserunner.sodium.lib=/nix/store/gaaqqkh7pvr85vh2vdclw8z2m4w1lq8q-libsodium-1.0.20/lib/libsodium.so \
  repowise distill ./mvnw -B -ntp \
  -Dmaven.repo.local=/tmp/doserunner-maven/repository clean verify
```

- V2 unit run: **16 passed**, zero failures/errors/skips; /tmp/c017-unit.log.
- Initial focused verify: **150 passed (89 Surefire + 61 Failsafe)**, zero
  failures/errors/skips. All 14 XML suites reconciled; /tmp/c017-focused.log and
  /tmp/c017-focused-counts.json. After adding explicit own-hold/outstanding guard
  and single-SPI-owner assertions, the two updated suites passed **20 tests**,
  zero failures/errors/skips; /tmp/c017-followup.log and
  /tmp/c017-followup-counts.json. These suites overlap the initial focused run.
- PackagedStrategyStartupIT runs the actual executable application via java -jar
  in fresh processes against isolated PostgreSQL, with real TCP Avro gRPC. Unset
  and explicit v1 choose near R-01 at battery20; v2 chooses R-02 at distance5 and
  battery100. Both GetEta and ReserveRobot observe that robot and ETA7. Blank/v3
  configuration and a deliberately removed v2 JAR exit nonzero before startup.
  JMS listeners/relay are disabled for these startup checks; separate real
  Artemis tests cover messaging. Logs: dispatch-service/target/c017-startup-*.log;
  focused copies saved under /tmp/c017-focused-reports/.
- Packaged discovery loads only built application/SPI/v2 artifacts under a
  platform-parent classloader, verifies both providers and no copied SPI classes.
  A separate javac test compiles a provider against the original interface and
  runs its unchanged bytecode against the extracted/new API default methods.
- V2 inherits the existing C003/C005/C015 suites: actual PostgreSQL lock waits,
  one-robot exclusivity, duplicate order identity, concurrent reservations,
  reservation/Artemis race, stored reply/expiry, route/commit rollback, persistent
  Avro pair recovery, immutable bytes and sequence retention all pass. The two
  synthetic sequence fixtures now explicitly mark their prior mission COMPLETED
  when manually freeing its robot; no production lifecycle change was made.
- Additional v2 cases verify aggregate real zeros/counts and terminal exclusion,
  inconsistent IDLE-with-ASSIGNED rejection, own/foreign hold behavior and workload
  outage preserving committed replies/bytes while new work rolls back. Binding/
  routing/workload fault doubles remain test-only. No production fake load source.

The initial, pre-review full clean reactor verify passed **503 tests (387 Surefire + 116 Failsafe)**,
zero failures/errors/skips, all **12 reactor entries successful**. Completed
2026-12-01T19:34:05+01:00 in 5:26. All **70 XML suites** are newer than this run's
start and reconcile by suite name/count with /tmp/c017-full-verify.log;
/tmp/c017-full-counts.json records the totals. Includes **8 real required
libsodium tests**, not remaining libroute integration. Final current reports and
packaged startup logs are archived under /tmp/c017-full-reports/. Interim running
counts included older reports from modules not yet reached; they are superseded
by this fresh final reconciliation.

The complete implementation and test sources stayed unchanged during this full
run. git diff --check and new-file whitespace checks passed. Candidate/RobotStatus
sources are byte-identical after relocation; all protected source/configuration,
Week 1 tracker and non-C017 Week 2 records are preserved. The same five existing
development container IDs remain, with no development rollout.

**Partial C017 awaits independent re-review; no independent approval claimed.**
C017 remains **in_progress**, with true queue-sensitive ranking outstanding.
No independent approval, hosted CI, Docker image rollout, true queue ranking,
new mission lifecycle, remaining C016 integration or full Notion coverage claimed.
The unchanged standalone Java 11 RobotLink build was not rerun.

## Independent review follow-up — duplicate provider origins

The independent partial C017 review requested changes for one Medium finding:
ServiceLoader deduplicates identical provider names before the existing count,
so two selected-provider JARs could silently select the first classpath origin.
The fix enumerates class-resource URLs before discovery, rejects distinct
origins with an error listing them, and counts repeated identical URLs once.
The original fixed v1/v2 mapping and ServiceLoader selection remain intact.
Scoring, SPI contracts, real-workload eligibility, C005/C015 and partial C016
are unchanged. Re-review is required; passing checks do not imply approval.

Targeted command:

```sh
rtk proxy env JAVA_HOME=/run/current-system/sw/lib/openjdk \
  MAVEN_USER_HOME=/tmp/doserunner-maven repowise distill ./mvnw -B -ntp \
  -Dmaven.repo.local=/tmp/doserunner-maven/repository -pl dispatch-service -am \
  -Dtest=DispatchConfigurationTest,NearestIdleRobotStrategyTest,DispatchStrategyCompatibilityTest,LoadAwareStrategyTest \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dit.test=PackagedDispatchStrategyIT,PackagedStrategyStartupIT \
  -Dfailsafe.failIfNoSpecifiedTests=false clean verify
```

Configuration-only tests passed **8 tests** (/tmp/c017-origin-unit.log).
The targeted clean verify passed **64 tests (55 Surefire + 9 Failsafe)** in
6 XML suites, zero failures/errors/skips; /tmp/c017-origin-focused.log,
/tmp/c017-origin-focused-counts.json and /tmp/c017-origin-focused-reports/.
The 8 configuration tests overlap this targeted total. A sandbox attempt could
not access Docker; the successful run used approved Docker access and disposable
PostgreSQL, without changing development services.

The packaged suite launches the actual Boot executable in fresh JVMs. Two copies
of the real v2 JAR are nested at distinct BOOT-INF/lib paths, in both orders.
Both exit nonzero with both origins listed in the tested order, before application
startup. Classpath/layers indexes are removed from these altered test fixtures
so Boot uses their entry order. Valid unset/v1/v2 startup and real GetEta/
ReserveRobot selection still pass, as do blank/v3 and missing-plugin rejection.
Unit cases repeat the same class-resource URL for each provider and verify that
both selections remain valid. Test-only altered executables are deleted and
child processes stopped; their logs are retained in the report archive.

The post-fix full Java 25 clean reactor verify used the same full command above
and passed **507 tests (389 Surefire + 118 Failsafe)**, zero failures/errors/skips,
all **12 reactor entries successful**. Completed 2026-12-01T20:00:41+01:00 in
5:30. All **70 XML suites** are fresh and reconcile by name/count with
/tmp/c017-origin-full-verify.log; /tmp/c017-origin-full-counts.json and
/tmp/c017-origin-full-reports/ retain the evidence. Includes the required 8 real
libsodium tests and existing v1/v2 C005/C015 PostgreSQL/Artemis/gRPC suites.
Java/POM/resource inputs stayed unchanged during the run. This result supersedes
the initial pre-review 503-test total for the current fix.

git diff --check and new-file whitespace checks passed. Only configuration, its
unit tests, the packaged-startup fixture, this document and C017's three harness
records changed for the fix. The Week 1 tracker, other Week 2 records, scoring,
SPI, workload/transaction code, partial C016 and protected source retain their
pre-fix contents. The same five development container IDs remain. C017 stays
**in_progress**, pending true queue-sensitive ranking and independent re-review
of this conservative partial slice. No commit, push, C018, hosted CI, Docker
rollout or remaining native integration was performed.

## Independent re-review approval

The focused read-only re-review approved partial C017 with zero Standards or
Spec findings. The previous Medium duplicate-provider-origin finding is resolved.
The reviewer independently reconciled 64 targeted tests across 6 suites and
507 reactor tests across 70 suites, zero failures/errors/skips, against retained
Maven output and XML testcases. Current verification inputs matched the tested
snapshot. This supersedes the earlier re-review-pending statements above.
C017 remains **in_progress**: true queue-sensitive ranking/full Notion coverage
and the separately owned remaining C016 native/I5 integration are outstanding.
