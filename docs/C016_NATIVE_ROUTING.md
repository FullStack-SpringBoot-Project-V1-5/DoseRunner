# C016 — dispatch preparation for native routing

Status: **in_progress**. The independent dispatch portion is implemented; real
FFM integration, native activation and joint I5 are outstanding. The production
`RoutePlanner` bean remains `ManhattanRoutePlanner`. There is no native failure
fallback: the native adapter is not registered or selected yet.

## Audit baseline and approved scope

The read-only preflight fetched `origin/develop` at
`65472534376e4aa29aed110b18ea8ba52ec26f59`. The current `artemis/week2` baseline is
`057f1e4f5862467b72f96bc6cebdea2db1e049a5`, containing C014 and C015 on top of
that develop commit. Chouket's native source is already present, introduced by
`2dcbe83cdfe10b10eaa0d20425469151955ebf6f` and merged through
`8c85f5b21511fcbab0c65d2338201c4e77824166`. No existing native commit needs
importing. No branch/history changes are part of this work.

The audit found a complete static-grid C A* and seven C test scenarios, but no
Java route binding, floor file or floor loader. `commons-native` currently binds
libsodium only. `docs/NicheIntegration-ffm.md` explicitly lists the Java route
binding and upcall variant as future work. The module's description advertises
them prematurely; `PROJECT_GUIDE.md` also has a stale native-status table.
`native/libroute.h` and actual Java source are authoritative.

Wassim approved the static 40-column, 25-row map, ASCII `.`/`#` format, frozen
coordinates, reachable pharmacy/seeded wards, no silent fallback, ETA = points
minus one, preservation of committed publications/reservation replies, and the
narrow dispatch Compose switch to `Dockerfile.native`. This does not authorize
changes in `commons-native/`, `native/`, frozen contracts or another owner's code.

## Floor and validation

`dispatch-service/src/main/resources/routing/floor.txt` is a synthetic map fixture
with walls and gaps, packaged with dispatch but not loaded by an active bean.
It is not a surveyed hospital map or a shared team map approval.

`HospitalFloor.load(InputStream)` requires exactly 25 rows of 40 ASCII characters:

- `.` becomes native occupancy byte 0; `#` becomes byte 1.
- LF/CRLF and one optional final newline are accepted. Blank rows, spaces,
  tabs, comments, headers, BOMs, non-ASCII bytes and other characters reject.
- Input reading is bounded to the maximum permitted CRLF file size plus one
  detection byte. I/O errors propagate; the caller owns/closes the stream.
- Frozen coordinates: top-left `(0,0)`, x = column 0..39, y = row 0..24.
  The occupancy array is row-major, `grid[y * 40 + x]`, and defensively copied.

`validateReachable(pharmacy, destinations)` uses a bounded four-neighbor flood
fill to validate map connectivity, not to produce dispatch routes. It rejects
blocked/out-of-bounds pharmacy or delivery cells and disconnected destinations.
The fixture test reads the actual order-service V2 seed SQL, finds PHARMACY and
all seven deliverable wards, and checks their coordinates against this map.
No order-service source or database is modified.

Before activation, configuration must supply the agreed delivery-point list and
call this validation with the configured pharmacy. Do not read another service's
SQL at runtime. Coordinate the static deployment list with Chbel/Chouket when ward
locations change; dispatch currently has no ward-catalog API or database copy.

## Proposed Java binding needed from Chouket

The inactive `NativeRoutePlanner.Binding` defines the requested callable shape:

```java
int[] route(int width, int height, byte[] grid,
            int sx, int sy, int gx, int gy);
```

Chouket can expose this method from a plain Java class in `commons-native`, then
dispatch can adapt it with a method reference (`binding::route`). No dependency
from the shared module to dispatch, Spring, Avro or `GridPoint` is needed. This
is a proposal for coordination, not an already implemented shared API.

Required behavior:

- Return a fresh, trimmed array of interleaved x,y pairs, start and goal included.
  A one-point route is valid. Return an empty array only for C `ROUTE_NO_PATH`.
- C positive return values count points, not movements or integers. Read exactly
  `2 * returnedPoints` integers. Never expose unused capacity or negative codes
  as an empty path.
- Validate dimensions, exact input buffer length and endpoints before the
  downcall. Allocate capacity for `width * height` points, with overflow checks.
  For C016 this is 1000 points / 2000 C integers.
- Translate C `-1`, `-2`, `-3`, missing library/symbol and invocation faults into
  explicit failures. Invalid Java inputs may use `IllegalArgumentException`;
  infrastructure/internal binding failures need a separate runtime exception,
  not `IllegalStateException` (currently mapped to gRPC FAILED_PRECONDITION).
- Use a cached library/handle with JVM lifetime and a confined arena per call.
  Be safe for concurrent gRPC and JMS calls; leak no `MemorySegment` to callers.
- Agree a route library path override, e.g. `doserunner.route.lib`; the existing
  sodium property does not configure libroute. No route override exists yet.

The existing C signature stays unchanged:

```c
int route(int w, int h, const uint8_t *grid,
          int sx, int sy, int gx, int gy,
          int *out_xy, int max_len);
```

Its FFM descriptor is:

```java
FunctionDescriptor.of(JAVA_INT,
    JAVA_INT, JAVA_INT, ADDRESS,
    JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT)
```

No callback/upcall is required for this approved static-grid slice. The C code
uses optimal four-connected A*, Manhattan heuristic and deterministic heap ties.
Its route order need not match the old X-first Manhattan planner.

## Adapter and idempotency

`NativeRoutePlanner` has no component annotation or configuration registration,
and the repository contains no production `Binding` implementation. Test doubles
appear only in tests. The adapter checks input endpoints and validates output
pair count, maximum size, endpoints, free cells, bounds, unique cells and unit
adjacency. It constructs `RoutePlanner.Route` with ETA = point count - 1.
Malformed binding output raises `InvalidNativeRouteException`; no-path raises
`IllegalStateException`. Binding failures propagate without fallback. Final
unreachable-destination RPC policy still needs coordination before activation;
the frozen EtaReply says available=false means no idle robot.

C005 still emits the complete route in RobotAssigned.path and omits its first
point in MissionCommand.waypoints. Zero distance yields one path point, ETA 0
and no command waypoints. The simulator's pharmacy convention is preserved.

Two small changes protect committed results from future route/map changes:

1. OrderValidatedFacade checks the inbox hash and mission publication before
   calculating a new route. Existing receipt replay returns unchanged; another
   event for an already published mission retains the original Avro bytes.
2. ReserveRobot returns an existing hold's stored ETA/reply, including expiry
   and consumed-hold handling, without invoking the planner. Conflicting requests
   still fail; retries never renew expiry. An ASSIGNED mission with no hold still
   uses the supplied destination to calculate ETA, as documented by C015.

New assignments still calculate a route inside the existing facade transaction.
A failure rolls back mission/BUSY, hold consumption, inbox, sequence and outbox.
The coordination-row → fleet-lock order is unchanged. Route computation now
occurs while these locks are held, acceptable for the fixed 1000-cell grid and
the existing small-fleet serialization. No message topology, transaction boundary,
outbox relay, request identity or database schema changes.

GetEta still invokes the injected planner and remains read-only. Robot selection
remains the approved nearest-to-pharmacy strategy; ETA excludes robot-to-pharmacy
travel. The approved Compose change selects the existing Dockerfile.native for
dispatch, providing libroute.so and the native-access flag on future builds.
No development service is rebuilt or restarted by this change.

## Remaining integration work

1. Chouket supplies/approves the shared Java binding and real FFM tests, including
   error handling, buffer conversion and concurrent calls; record its exact SHA.
2. Agree the Java class/construction method, library-path setting and unreachable
   gRPC policy with Chouket/Chbel. Keep native faults separate from domain errors.
3. Agree ownership/content of the deployment map and delivery-point configuration.
   Validate all configured endpoints at startup. Existing publications/replies
   stay immutable; new requests use the newly deployed static map.
4. Add the parent-managed commons-native dependency to dispatch and native-access
   test flags; create the real binding and validated floor in configuration, then
   explicitly replace the Manhattan bean. Fail startup for missing native/map
   prerequisites. Never catch those failures to select Manhattan automatically.
5. Exercise real libroute with blocked/unreachable, boundary and zero-distance
   cases; prove detour ETA/path mapping over gRPC and real Artemis into robot-sim.
   Test rollback and committed replay with the real binding. Unit doubles do not
   establish this acceptance.
6. Build/run the native dispatch image in isolation, prove actual Java libroute
   loading, validate required-native CI coverage and demonstrate joint I5. The
   existing ffm-smoke target tests sodium only; Docker builds skip Java tests.

No C017, ROS Java 11 artifact change, dynamic obstacle work, shared migrations,
Git publication or full C016 acceptance is included.

## Partial verification

The unit suite covers strict parsing, current seed-map connectivity, defensive
copies and output validation using test-only binding doubles. PostgreSQL/real
gRPC tests cover stored replies through routing failure, expiry and consumption,
plus rollback. The existing real Artemis test also disables routing after a
successful publication, then checks duplicate delivery/new event receipt and
byte-identical committed payloads. These are dispatch guarantees, not FFM proof.

Commands, exact observed counts and any execution limitations are recorded in
progress.md and C016's feature_list_week2.json evidence. C016 remains in_progress.

Observed Java 25 verification: **84 focused tests** (58 Surefire + 26 Failsafe)
and **433 full reactor tests** (352 Surefire + 81 Failsafe), all zero failures,
errors or skips. Full verification passed all 11 entries with required existing
libsodium checks. No real libroute downcall, native Docker build, joint I5,
standalone Java 11 rerun or hosted CI success is claimed.
