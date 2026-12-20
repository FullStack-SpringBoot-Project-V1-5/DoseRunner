# C016 — Native libroute integration and 40x25 hospital floor (I5)

Status: **passed** (technical acceptance, 2026-12-20). No publication or team-witnessed Day 14 gate is claimed.

## Reused implementation and review

This increment reuses Chouket's PR #22 at
`7b6d98ebac19ea5567bc6580f1272142f0e05435`. It imports his `LibRoute`,
real FFM tests, `route_cb` addition and C tests, native routing configuration,
and initial routing tests. His bridge and C implementation are unchanged;
one concurrency regression extends his Java tests. No second FFM binding,
pathfinder, schema change, branch merge or teammate service change is introduced.

The bridge retains the original `route` ABI and adds the callback variant.
It returns trimmed interleaved x/y arrays including both endpoints; zero means
no path and negative native return codes throw. Cached method handles use a
JVM-lifetime library; each downcall/upcall has a confined arena. Callback
exceptions return to Java rather than escaping through C. Concurrent calls
are covered with independent buffers and upcalls.

The existing `NativeRoutePlanner` continues to validate endpoint cells,
pair count, bounds, free cells, unique cells, adjacency and final destination.
It supplies ETA = number of movement steps, not number of points.

## Floor and startup validation

The bundled `dispatch-service/src/main/resources/routing/floor.txt` remains the
approved synthetic 40-column by 25-row fixture, not a surveyed hospital map.
Only ASCII `.` (free) and `#` (blocked) are accepted. LF/CRLF and one final
newline are supported; other syntax, oversized input or wrong dimensions fail.
Coordinates stay top-left (0,0), x = column, y = row, row-major occupancy.

Native startup now validates the configured pharmacy and **every configured
delivery point**, replacing PR #22's empty destination list. The deployment
list lives in `dispatch.routing.delivery-points` in `application.yml`:

| Ward | x | y |
|---|---:|---:|
| CARDIO-2 | 12 | 3 |
| ICU-1 | 20 | 2 |
| ER | 5 | 10 |
| PEDS-3 | 8 | 15 |
| ONCO-1 | 18 | 12 |
| SURG-2 | 25 | 8 |
| MAT-1 | 3 | 18 |

An absent/empty list, blocked or out-of-bounds endpoint, or a destination
disconnected from the pharmacy prevents native startup. The existing bounded
flood fill validates connectivity; native A* produces mission routes.
A real Spring integration test checks that the bound deployment list matches
all seven wards in the actual order-service seed SQL and obtains native routes.
No other service's SQL is read at runtime. Catalog changes require coordinating
this static list; there is no runtime ward-catalog API in the agreed scope.

## Activation, packaging and CI

`RoutingConfiguration` owns the single planner bean. The standalone/test
default stays explicitly Manhattan for compatibility with the existing suite.
Select native with `DISPATCH_ROUTING_PLANNER=native`; Compose selects it by
default and retains dispatch's existing `Dockerfile.native`. Explicit
`manhattan` remains available; unknown selections fail. There is no automatic
fallback after a native, map or library failure.

The native image compiles/tests C, packages the commons-native dependency,
installs `libroute.so` under `/usr/local/lib`, runs `ldconfig`, and enables
native access. Library override: `-Ddoserunner.route.lib=/absolute/path/libroute.so`.

CI already built `native/libroute.so` but Java could not find it. The Maven
step now has `LD_LIBRARY_PATH: ${{ github.workspace }}/native` and retains
`DOSERUNNER_NATIVE_REQUIRED=true`, so missing libraries fail instead of skipping.
Both native and dispatch test JVMs enable native access. Local Linux verification
uses the same library-path mechanism. NixOS additionally needs its existing
libsodium property override; this is process-local and unrelated to routing.

## Route, failure and replay behavior

- `RobotAssigned.path` includes pharmacy and destination. Command waypoints
  exclude the start. Zero distance remains one path point, ETA 0, no waypoints.
- Invalid/blocked endpoints raise invalid-input errors. No route raises the
  existing domain precondition failure; Fleet RPC reports FAILED_PRECONDITION.
  `EtaReply.available=false` keeps its frozen no-eligible-robot meaning.
- Native computation faults are wrapped at the dispatch boundary so Fleet RPC
  reports INTERNAL, rather than confusing an infrastructure fault with a
  domain precondition or client error. Startup library faults fail startup.
- New assignment failures roll back mission, BUSY state, inbox and outbox work;
  no invalid command is published. Existing committed publications and stored
  reservation replies retain their prior bytes and ETA on retry.
- C015 ETA/reservation and C021 recovery use the same injected planner.
  Robot selection, transaction/lock order and all frozen contracts remain intact.

## Reproduction and evidence

On Linux with Java 25, Docker and libsodium installed:

```bash
rtk proxy make -C native clean all test
rtk proxy env DOSERUNNER_NATIVE_REQUIRED=true LD_LIBRARY_PATH="$PWD/native" repowise distill ./mvnw -B -ntp clean verify
rtk proxy env DOSERUNNER_NATIVE_REQUIRED=true LD_LIBRARY_PATH="$PWD/native" python3 dispatch-service/src/test/joint/run-i5.py --evidence /tmp/c016-i5-new
```

Use the Maven wrapper/cache and NixOS Java/libsodium settings from
`docs/VERIFICATION.md` and the recorded session evidence when applicable.
The I5 runner requires the freshly packaged robot-sim JAR from full verify.
It copies current source into a new external evidence directory, uses isolated
PostgreSQL/Artemis Testcontainers, records input/JAR hashes, and shuts down its
simulator process. It does not touch development containers or volumes.

`NativeRoutingIT` proves a native wall detour through real gRPC and Artemis,
frozen event/command encoding, immutable replay and rollback on invalid routing.
The I5 fixture also starts the packaged simulator and checks all 23 movements,
in order at one cell per second, to CARDIO-2 (12,3). Order-authority acceptance
is synthetic in this dispatch-owned demonstration; it is not the full order saga
or a claim that the team has witnessed/passed the Day 14 gate.

Original completion logs and reports: `/tmp/c016-completion/`. Commands, counts and
outcomes are recorded in C016's tracker evidence, `progress.md`, and
`session-handoff.md`. Hosted CI and teammate-witnessed acceptance are separate.

Observed results: **41 focused tests**, **590 full Java 25 clean-verify tests**
(424 Surefire + 166 Failsafe), and **3 automated I5 tests**, all with zero
failures, errors or skips. C checks, native image runtime probes and Compose
validation passed. Full verify finished at 14:51:34+01:00 in 7m24s; I5 finished
at 18:35:12+01:00 in 45.792s. Reports and input fingerprints are archived under
`/tmp/c016-completion/`.

### Verification on merged develop

After PR #22 merged, the C016 completion was applied to develop commit
`45927246ff0f8bbee5b5af9c67d499fbca3ee1a9` on `artemis/c016-native-completion`.
The existing native bridge, C implementation, Compose integration fixes and Avro
compatibility CI job are retained; the follow-up contains only C016 completion.

Fresh Java 25 verification: focused **41 passed**; full clean verify **730 reported
tests (729 executed, one conditional Avro baseline skip)**, zero failures/errors,
98 XML suites and all 12 reactor entries successful. The explicit merged-develop
schema baseline gate then passed **6/6 with zero skips**; these tests overlap the
full run. Fresh automated I5 passed **3/3 with zero failures/errors/skips**, using
the simulator packaged by that full verify. Native C checks also passed.
Evidence: `/tmp/c016-publication/` (logs, archived full XML reports, counts, schema
baseline and I5 input/JAR fingerprints). Earlier independent C016 review approved
the implementation; this publication verification does not establish hosted CI,
a deployed full saga or teammate-witnessed Day 14 acceptance.
