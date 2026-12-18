# C022 — Fleet board DLQ message count and last error

The existing `/ui/fleet` Thymeleaf board now includes a read-only DLQ panel.
Its two-second HTML refresh, fleet rows, active missions, escaping and no-store
response remain intact. No contracts, teammate services or broker configuration
are changed. No replay, consumption, deletion or payload display is added.

## Decisions and meaning

- Transport: the installed Artemis JMS management API, requesting only the
  `messageCount` attribute of `queue.DLQ` through `activemq.management`.
  The reply consumer belongs to a temporary reply queue, never to DLQ.
- Credentials: reuse `spring.artemis.user/password`. The current broker gives the
  `amq` role management access; this feature does not introduce or broaden roles.
  Deployment credentials must allow management requests and creation, consumption
  and deletion of temporary reply queues. A separately restricted management
  identity is a future coordinated broker-security change, not a C022 requirement.
- Last error: the current producers and rollback paths do not persist consumer
  exception text in the frozen messages. A populated DLQ therefore displays
  **Unavailable** and directs operators to correlated application logs; an empty
  queue displays **None (queue empty)**. This is not a retained error history.
  No new application-side error store, invented error header, raw broker reply,
  message body or arbitrary message property is exposed on the public board.
- Time: **Last query completed (UTC)** is the completion time of the last query
  attempt, including a failure. It is neither the message send time nor the time
  of a failed delivery. No last-error occurrence timestamp is claimed.
- Sampling: `DlqBoardFacade` polls every two seconds after the prior query finishes.
  The facade owns one dedicated Spring `ThreadPoolTaskScheduler`; it does not
  use the business scheduler shared by outbox publication and mission recovery.
  Application shutdown interrupts the poll and awaits termination for up to five
  seconds before the dependent reader factory is closed.
  The controller reads only the volatile immutable snapshot, outside the fleet DB
  transaction. HTTP requests never connect to the broker or wait for a query.
  A failed query hides the count. A snapshot older than ten seconds is marked
  stale and also hides its count; an initial page says it has not yet queried.
- Bounds: a dedicated Artemis connection factory retains the configured URL and
  HA connectors, with initial/reconnect attempts zero and call/failover/response
  waits of one second. Business-client retries remain unchanged. Transport setup
  and resource cleanup can add time; these are not a total HTTP timeout because
  broker I/O runs only in the scheduled poll. One polling scheduler is created
  for the facade lifecycle; no per-request or per-poll executor is created.
  Connection/session/reply resources close after every query; the dedicated
  factory closes with the application.
- Failures: authentication/authorization (`JMSSecurityException`), broker rejection
  of a management request and transport/management unavailability have distinct
  statuses. None is reported as zero messages. No exception details or credentials
  are rendered. Existing single-broker and HA environment variables are reused.

The [Artemis management guide](https://artemis.apache.org/components/artemis/documentation/latest/management.html)
describes JMS attribute requests and queue message counts. This implementation
uses only a count request; test fixtures browse DLQ to independently verify that
polling leaves messages and delivery counts unchanged.

## Verification

Commands from the repository root, NixOS Java 25 and the existing Maven wrapper:

```sh
export JAVA_HOME=/run/current-system/sw/lib/openjdk
export MAVEN_USER_HOME=/tmp/doserunner-maven
rtk proxy repowise distill ./mvnw -B -ntp \
  -Dmaven.repo.local=/tmp/doserunner-maven/repository -pl dispatch-service -am \
  -Dtest=DlqBoardTest,DispatchArchitectureTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dit.test=DlqManagementIT,FleetBoardIT verify
rtk proxy repowise distill ./mvnw -B -ntp \
  -Dmaven.repo.local=/tmp/doserunner-maven/repository -pl dispatch-service -am \
  -Dtest=DlqBoardTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dit.test=ArtemisHaIT verify
rtk proxy repowise distill ./mvnw -B -ntp \
  -Dmaven.repo.local=/tmp/doserunner-maven/repository clean verify
```

Full verification needs the documented process-only NixOS native-library override
when libsodium is not on the loader path; do not edit the native module for this.
Tests use disposable Artemis 2.44.0/PostgreSQL 16.16 containers and preserve the
existing development containers/volumes. HA probe clients use packaged runtime
libraries and Java 25 inside the existing isolated replicated network.

| Criterion | Evidence |
| --- | --- |
| Count and honest last error | `DlqBoardTest` renders empty/populated/recovered states; `FleetBoardIT` renders real poisoned telemetry count and unavailable error text |
| Non-destructive | `DlqManagementIT` rolls poison back three times, compares count and browsed IDs/delivery counts before/after repeated queries, verifies zero delivering messages |
| Failure differs from empty | Unit/render tests cover denied credentials, rejected management, outage, initial and stale states; broker test stalls/unpauses Artemis and tests invalid credentials |
| Existing board and refresh | Existing `FleetBoardIT` remains; new HTTP outage case checks response under two seconds while polling a paused broker; rendering checks retain fleet/mission content and refresh |
| Scheduler isolation and shutdown | `DlqBoardTest` starts real Spring scheduling, stalls DLQ polling, observes three business ticks, and verifies context closure interrupts and terminates the worker |
| HA | Existing `ArtemisHaIT` now executes the actual reader using the Compose-style two-connector URL before and after primary loss, retaining its Avro/persistence/policy assertions |

Fresh commands, results and limitations are recorded
in the C022 progress entry and session handoff. Test-rendered HTML snapshots are
written to `dispatch-service/target/c022-fleet-{populated,unavailable}.html` for
visual inspection. No hosted CI, live teammate acceptance or publication is implied.

2026-12-18 fresh full clean verification: **574 passed** (411 Surefire +
163 Failsafe), 79 XML suites, all 12 reactor entries successful, zero failures,
errors or skips. Focused pre-final-HTTP checks: 19 passed (11 unit/architecture +
8 integration); separate HA selection: 3 passed (2 unit + 1 HA). Selections
and full counts overlap. Full reports supersede focused evidence for the final
HTTP outage test. `/tmp/c022/` contains logs, fresh report copies, count and
preservation manifests, and visual evidence.

After the default Chrome tools failed, Playwright used the user's installed
Brave (`/run/current-system/sw/bin/brave`) in a temporary headless profile.
Manually inspected screenshots of the populated and unavailable HTML captured
by the real HTTP/broker integration test at desktop and mobile widths. DLQ
status/count/error explanation and all three robot rows remained readable;
2-second refresh metadata remained present and mobile had no document overflow.
This checks captured server-rendered pages, not a live development deployment.
Artifacts: `/tmp/c022/{populated,unavailable,unavailable-mobile}.png`,
`visual.json`, `visual.cjs` and `pages/`. No user browser profile was changed.

The initial independent review requested changes because DLQ polling shared the
business scheduler. The follow-up isolates polling and adds a real Spring-context
regression proving business ticks continue during a stalled DLQ query and context
shutdown interrupts and terminates its worker. Fresh follow-up verification is
recorded in progress and handoff; independent re-review is still outstanding under
the tracker's workflow. C022 remains `in_progress`, ready for independent review.
No independent approval, hosted CI, live teammate acceptance or publication is
claimed. No C023 work, commit, push, merge or branch change occurred.


2026-12-18 review-fix verification supersedes the earlier 574-test baseline:
**22 focused tests passed** (12 unit/architecture + 10 broker/HTTP/HA integration).
Full Java 25 Maven `clean verify`: **575 passed** (412 Surefire + 163 Failsafe),
79 XML suites, all 12 reactor entries successful, zero failures/errors/skips,
7m12s; finished 2026-12-18T22:40:31+01:00. Logs, archived XML and count manifests:
`/tmp/c022-fix/`. Initial sandbox Mockito attachment failure was environmental;
host rerun passed. No new visual, hosted-CI or independent re-review claim.


2026-12-18 independent re-review: **APPROVE**. Current-source runtime probe
confirmed business ticks continue during a stalled DLQ poll and shutdown stops
its worker before closing the reader factory. Reviewed compiled-code/template
correspondence and retained 575 full/22 focused tests; no new actionable bugs.
Report: `/tmp/c022-rereview/review.md`. C022 acceptance and independent review
are complete; earlier pending-review statements above are historical. Wassim
subsequently authorized publication of the reviewed C022 implementation, tests
and this runbook only. Local harness and unrelated C017 files remain excluded.
No new Maven, broker/HA, browser or hosted-CI run during publication.
