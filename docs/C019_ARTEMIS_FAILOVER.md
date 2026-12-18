# C019 — Manual Artemis failover and mission continuity verification

2026-12-03 acceptance-gate continuation: the standalone outbox fixture now
publishes RobotAssigned first, proves the next relay cannot send an unaccepted
command, and seeds an explicitly synthetic durable acceptance before the fault
window. Command bytes/sequence/duplicate identity and retry/lock observations are
retained. `SYNTHETIC_ACCEPTANCE_STAGED` is not a joint order-service saga proof.
The prior manual demonstration below remains evidence for its recorded revision;
the adapted fixture requires a new operator-run demonstration before claiming
the new protocol has the same live failover proof. No broker lifecycle tooling,
C018 replication policy or historical evidence is changed.

## Current scope — approved simplification, 2026-12-03

The original requirement is to manually kill the primary during a mission and
observe automatic reconnection without losing a command. C019 is **passed** following final independent review and focused re-review
approval on 2026-12-03. All five tracker acceptance criteria are evidenced below.
C018 is approved/passed. This runbook supersedes the
automated lifecycle instructions in the historical sections below. The local
tracker is a decomposition of user-supplied Notion checkboxes; live Notion access
returned 404 during reassessment, so no refreshed remote requirement is claimed.

`run-c019.py` prepares local files and verifies observations. Its Docker boundary
allows only inspect, logs, ps and one fixed read-only Jolokia curl command. It has
no fixture launch, pause, kill, stop, remove, restart, reconciliation or cleanup
path. Infrastructure changes below are explicit operator commands. Ctrl-C,
readiness rejection, diagnostic errors and failed inspections cannot trigger
broker shutdown. The previous High unconditional-cleanup and Medium interrupted-
cleanup findings are removed with that lifecycle code, rather than patched with
more states or signal handling.

Keep the existing Java probe's mission-specific assertions: original persistent
Avro identity/bytes survive, the existing connection reports FAILOVER_COMPLETED,
robot process identity is unchanged, cells/battery/sequence remain consistent,
three distinct replay traces receive post-send acknowledgments (including the
completed replay), and a subsequent mission reaches its destination. Positive
acknowledgment is required; absence of extra telemetry alone cannot pass a replay.
Polling and JMS receive deadlines are checked before and after predicates/receives.

The same existing probe includes **supplementary C005/C014 checks**, beyond the
original mission requirement: a brief manual pause makes two outbox DB lock holds
observable, competing transactions time out, pending work recovers, stable bytes/
IDs/deadline survive retry and a simulated sent-marker-loss replay is suppressed
while the broker's finite duplicate cache remains populated. Keeping these checks
in the existing probe avoids introducing another harness or configurable mode.
Only the newly created synthetic database is changed by these messaging/DB probes.


The current synthetic first mission spans 90 cells (one cell/second), leaving
room for human fault injection and unequal client recovery speeds. Its destination
is (90,0); sequence2 still reaches (3,0), final battery7. A 12-cell manual attempt
was correctly rejected because the simulator finished before the slower observer
sent its active-after-failover replay. That failed attempt is retained; no active
replay assertion was weakened. Probe completion now has a strict210s overall bound;
activation/reconnection/telemetry/DB-lock bounds remain60/90s. Java per-telemetry
receive/destination window is180s (90s recovery plus 88 remaining cell steps),
with the overall210s check enforced independently. Outbox lock recovery is checked
before the long destination wait. An intermediate90-cell run was rejected at its
old90s destination window; its JVM assertion is preserved in client.log. Existing
historical12-cell evidence is unchanged.

## One operator session, one exclusive pair lock

Use Bash from the repository root. Run each block in order, in the **same shell**;
stop on any nonzero result and follow the interruption procedure. Do not put the
commands in an unattended script or add an automatic EXIT cleanup trap. `rtk proxy`
wraps the operator shell, including its builtins and commands:

```bash
rtk proxy bash --noprofile --norc -i
```

Inside it, establish the lock **before any preflight or Docker operation**:

```bash
umask 077
export C019_PROJECT=doserunner-c019-$(date -u +%Y%m%d%H%M%S)-manual
export C019_EVIDENCE=/tmp/${C019_PROJECT#doserunner-}
export C019_LOCK_FD=9 JAVA_HOME=/run/current-system/sw/lib/openjdk
mkdir -p /tmp/doserunner-c019-locks
exec 9> /tmp/doserunner-c019-locks/$C019_PROJECT.lock
flock -n 9
```

An overlapping session must use the same project lock path and fails `flock -n`.
Never unlink/replace lock files. The private lock directory and inherited FD's
owner/mode/inode are checked by every helper invocation; the helper obtains the
exclusive lock on that same open description, which remains open in the shell
between commands and after helper failure. Retain FD9 until manual shutdown and
final inspection are complete. This is single-host cooperative access, not
protection against another manual Docker operator or distributed fencing.

Build the unchanged applications first using the Maven command below, then:

```bash
rtk proxy python3 -B deploy/compose/c019/run-c019.py prepare \
  --project "$C019_PROJECT" --evidence "$C019_EVIDENCE"
export HISTFILE="$C019_EVIDENCE/operator.history" HISTTIMEFORMAT='%F %T %z '
set -o history
```

`prepare` requires a new directory outside Git, extracts the three executable
JARs, records source/JAR SHA256, compiles the existing probe and runs its seven
Docker-free Java deadline checks. It does not access Docker. Do not rebuild JARs
while preparing the runtime. Record baseline container/volume inventories outside
Git before setup; preserve all pre-existing resources. Choose an unused project:
`docker ps -a --filter label=com.docker.compose.project="$C019_PROJECT"` and
`docker volume ls --filter label=com.docker.compose.project="$C019_PROJECT"`
must show none. Never reuse any prior failed-over pair or its volumes.

## Manual environment preparation

All commands target a new project and new volumes. Default Compose/C018 files
are unchanged. No application profiles or default development containers start.

```bash
export ARTEMIS_USER=artemis ARTEMIS_PASSWORD=artemis
export ARTEMIS_CLUSTER_PASSWORD=$(python3 -B -c 'import secrets; print(secrets.token_hex(24))')
export ARTEMIS_HA_PRIMARY_PORT=0 ARTEMIS_HA_BACKUP_PORT=0
export ARTEMIS_HA_PRIMARY_CONSOLE=0 ARTEMIS_HA_BACKUP_CONSOLE=0
rtk proxy docker compose -p "$C019_PROJECT" -f deploy/compose/docker-compose.yml \
  -f deploy/compose/docker-compose.ha.yml config -q
rtk proxy docker compose -p "$C019_PROJECT" -f deploy/compose/docker-compose.yml \
  -f deploy/compose/docker-compose.ha.yml up -d --wait --wait-timeout 150 artemis artemis-backup
export C019_PRIMARY=$(docker compose -p "$C019_PROJECT" -f deploy/compose/docker-compose.yml \
  -f deploy/compose/docker-compose.ha.yml ps -q artemis)
export C019_BACKUP=$(docker compose -p "$C019_PROJECT" -f deploy/compose/docker-compose.yml \
  -f deploy/compose/docker-compose.ha.yml ps -q artemis-backup)
rtk proxy docker inspect "$C019_PRIMARY" "$C019_BACKUP"
# Verify full IDs, project/service labels and distinct project-owned volumes above.
rtk proxy docker update --restart=no "$C019_PRIMARY"
rtk proxy python3 -B deploy/compose/c019/run-c019.py preflight \
  --project "$C019_PROJECT" --evidence "$C019_EVIDENCE"
```

Both brokers must report ReplicaSync=true, intended active/passive roles and the
same NodeID. Container health alone does not pass. Stopped/restarted/ambiguous
brokers or a previously activated backup reject with no infrastructure mutation.
The primary restart policy change applies only to this new disposable container;
it prevents a stale primary automatically resuming after manual kill.

```bash
rtk proxy docker run -d --name "$C019_PROJECT-postgres" \
  --label io.doserunner.c019.project="$C019_PROJECT" --label io.doserunner.c019.role=postgres \
  --network "$C019_PROJECT"_default --network-alias c019-postgres \
  -e POSTGRES_USER=c019 -e POSTGRES_PASSWORD=c019-test \
  --mount type=volume,source="$C019_PROJECT-postgres-data",target=/var/lib/postgresql/data postgres:16.16
rtk proxy docker exec "$C019_PROJECT-postgres" pg_isready -U c019
```

Repeat only `pg_isready` until accepting connections (maximum 60s). A failed or
timed-out launch is ambiguous: **do not repeat docker run**. Inspect the intended
name and labels, retain that resource for manual shutdown, and abort the run.
Docker-free lifecycle-reconciliation tests are retired with the removed code;
there is no automated attempt to discover, resume or remove an ambiguous launch.

```bash
export HA_URL='(tcp://artemis:61616,tcp://artemis-backup:61616)?ha=true&reconnectAttempts=-1&initialConnectAttempts=0&callTimeout=2000&consumerWindowSize=0'
export JDBC_URL=jdbc:postgresql://c019-postgres:5432/c019
export SPRING_ARTEMIS_BROKER_URL="$HA_URL"
export SPRING_ARTEMIS_USER="$ARTEMIS_USER" SPRING_ARTEMIS_PASSWORD="$ARTEMIS_PASSWORD"
rtk proxy docker run -d --name "$C019_PROJECT-robot" \
  --label io.doserunner.c019.project="$C019_PROJECT" --label io.doserunner.c019.role=robot \
  --network "$C019_PROJECT"_default \
  --mount type=bind,source="$C019_EVIDENCE/runtime/robot.jar",target=/app/robot.jar,readonly \
  -e SPRING_ARTEMIS_BROKER_URL -e SPRING_ARTEMIS_USER -e SPRING_ARTEMIS_PASSWORD \
  eclipse-temurin:25.0.5_8-jre java -jar /app/robot.jar
rtk proxy timeout 90 bash -c 'until docker logs "$C019_PROJECT-robot" 2>&1 | rg -q "Started RobotSimApplication"; do sleep 0.2; done'
rtk proxy docker inspect "$C019_PROJECT-robot" > "$C019_EVIDENCE/robot-before.json"
rtk proxy date -u +%FT%T.%NZ > "$C019_EVIDENCE/robot-ready"
rtk proxy docker run -d --name "$C019_PROJECT-probe" \
  --label io.doserunner.c019.project="$C019_PROJECT" --label io.doserunner.c019.role=probe \
  --network "$C019_PROJECT"_default \
  --mount type=bind,source="$C019_EVIDENCE/runtime",target=/probe,readonly \
  --mount type=bind,source="$C019_EVIDENCE",target=/evidence \
  -e HA_URL -e JDBC_URL -e ARTEMIS_USER -e ARTEMIS_PASSWORD \
  eclipse-temurin:25.0.5_8-jre java -cp "$(cat "$C019_EVIDENCE/classpath")" C019Probe
```

Secrets are passed by environment variable name; do not use shell tracing or dump
credentials into public logs. The evidence directory is private and Docker inspect
records inside it include environment configuration.

## Manual fault and automated observations

Run these blocks promptly once the probe starts (its marker waits are finite):

```bash
rtk proxy timeout 90 bash -c 'until test -f "$C019_EVIDENCE/mission-active"; do sleep 0.2; done'
rtk proxy python3 -B deploy/compose/c019/run-c019.py preflight \
  --project "$C019_PROJECT" --evidence "$C019_EVIDENCE"
# Supplementary outbox-lock check only: the fresh preflight must succeed first.
rtk proxy docker pause "$C019_PRIMARY"
rtk proxy date -u +%FT%T.%NZ > "$C019_EVIDENCE/primary-paused"
rtk proxy timeout 30 bash -c 'until test -f "$C019_EVIDENCE/locks-held"; do sleep 0.2; done'
rtk proxy python3 -B deploy/compose/c019/run-c019.py preflight --paused \
  --project "$C019_PROJECT" --evidence "$C019_EVIDENCE"
```

The paused preflight uses the last unpaused primary management snapshot because
its JVM cannot answer while paused. It checks fresh primary Docker identity/
paused state and fresh backup sync/role/NodeID. If backup activated early or any
state is unknown, **do not resume the primary**; use manual containment below.
The actual kill is a separate explicit operator action:

```bash
rtk proxy python3 -B -c 'import json,time,datetime,os,pathlib; pathlib.Path(os.environ["C019_EVIDENCE"],"primary-killed").write_text(json.dumps({"at":datetime.datetime.now(datetime.timezone.utc).isoformat(),"monotonic":time.monotonic()}))'
rtk proxy docker kill --signal KILL "$C019_PRIMARY"
rtk proxy python3 -B deploy/compose/c019/run-c019.py observe \
  --project "$C019_PROJECT" --evidence "$C019_EVIDENCE"
rtk proxy python3 -B deploy/compose/c019/run-c019.py verify \
  --project "$C019_PROJECT" --evidence "$C019_EVIDENCE"
```

Bounds start at the saved monotonic time immediately before the operator kill:
backup activation <60s, observer reconnect/telemetry/outbox lock recovery <=90s,
probe completion <210s. Successful predicates that return late are rejected.
`observe` requires primary stopped/unpaused, exit137, no OOM/restart, backup active
with the original NodeID, then writes the local backup-active marker. Role-specific
C018 backup health may be unhealthy after takeover; management is authoritative.
`verify` records combined stdout/stderr broker/client logs, replay acknowledgments,
process identity and result.json. A failed helper leaves infrastructure as it was.

## Safe interruption and manual shutdown

Ctrl-C stops the foreground observation; it does not stop containers. **Stay in
the locked shell.** No automatic cleanup, restart or failback follows. Record the
last successful step and inspect exact IDs/ownership before each manual action.
Do not release FD9 or close this shell while resources are unresolved. If the
shell itself dies, reacquire the same project lock in a recovery shell before
inspection; never assume the old operation finished or rerun setup blindly.

Before fault injection, preserve an eligible running pair on rejection; optionally
stop only your verified fixtures. If retiring the dedicated pair before any fault,
stop the backup first, verify stopped, then stop the primary. No broker kill is
required merely because preflight rejected.

Once pause/kill was attempted, or the fault phase is unknown:

1. Inspect the original full primary ID and project/service labels from pair.json.
   Manually `docker kill --signal KILL "$C019_PRIMARY"` if not confirmed stopped.
   Verify Running=false and Paused=false. **Never unpause/start/restart it.**
2. If primary fencing cannot be confirmed, independently stop the ownership-verified
   backup immediately. If that stop fails, attempt its explicit kill independently.
   Verify both final states; do not proceed as though uncertainty were success.
3. Independently inspect and stop each new fixture and the backup. A failed stop
   must not skip the other commands. For this runbook no container removal is
   necessary: preserve unresolved containers/data and record the failures.

For normal post-verification shutdown, first confirm primary already fenced.
Before each stop below inspect the target and verify its exact project/role label
(or Compose project/service for the backup), full ID and original creation record:

```bash
rtk proxy docker inspect "$C019_PRIMARY"
rtk proxy docker inspect "$C019_PROJECT-probe"
rtk proxy docker stop --time 10 "$C019_PROJECT-probe"
rtk proxy docker inspect "$C019_PROJECT-robot"
rtk proxy docker stop --time 10 "$C019_PROJECT-robot"
rtk proxy docker inspect "$C019_PROJECT-postgres"
rtk proxy docker stop --time 10 "$C019_PROJECT-postgres"
rtk proxy docker inspect "$C019_BACKUP"
rtk proxy docker stop --time 20 "$C019_BACKUP"
rtk proxy docker inspect "$C019_PRIMARY" "$C019_BACKUP" \
  "$C019_PROJECT-probe" "$C019_PROJECT-robot" "$C019_PROJECT-postgres" \
  > "$C019_EVIDENCE/manual-shutdown.json"
rtk proxy docker logs --timestamps "$C019_PROJECT-postgres" > "$C019_EVIDENCE/postgres.log" 2>&1
history -w
```

Inspect manual-shutdown.json: all five Running=false/Paused=false. If any operation
failed, keep the lock and record its full ID, observed state, error and next manual
action in a private operator report; do not claim completed shutdown. Collect
primary/backup/robot/probe logs independently with `2>&1` even if another log
collection timed out or cannot be saved. Log failures are diagnostic only and must
not delay necessary containment. Never remove unverified resources, volumes or
networks; never `down -v`, prune, unpause or restart a failed primary. Backup data
is authoritative; C018 controlled manual failback remains documented but unexecuted.

Only after final state inspection confirms all five containers stopped/unpaused
and no unresolved resources remain, release the session lock and leave the shell:

```bash
exec 9>&-
exit
```

## Verification and evidence provenance

```bash
rtk proxy python3 -B deploy/compose/c019/test_runner.py
rtk proxy python3 -B deploy/compose/check-ha.py
rtk proxy env JAVA_HOME=/run/current-system/sw/lib/openjdk \
  MAVEN_USER_HOME=/tmp/doserunner-maven DOSERUNNER_NATIVE_REQUIRED=true \
  JAVA_TOOL_OPTIONS=-Ddoserunner.sodium.lib=/nix/store/gaaqqkh7pvr85vh2vdclw8z2m4w1lq8q-libsodium-1.0.20/lib/libsodium.so \
  repowise distill ./mvnw -B -ntp -Dmaven.repo.local=/tmp/doserunner-maven/repository clean verify
rtk git diff --check
```

Current manual-run evidence and current test totals are recorded below after
execution. Historical64 Python/7Java/54focused/510reactor results remain valid
for their recorded revisions; deleted lifecycle tests are not counted as current
coverage. Existing useful isolation/replication/identity/replay/deadline/transcript
tests remain. No exactly-once, production HA, hosted CI or manual-failback claim.
Demo-only split-brain protection, uncertain JMS transactions, prolonged database
locks, finite duplicate-cache retention and volatile simulator history remain.
Java11 RobotLink connectivity was verified in C018; Java11/ROS failover and actual
ROS-container/host integration remain unverified and deferred to C023.

## Current executed evidence — 2026-12-03

| Check | Current result |
|---|---|
| Python safety | 38 passed =25 retained valid historical tests +13 new; zero failures/errors/skips |
| Standalone Java | 7 deadline/receive checks passed; separate from Maven |
| Focused Java25 Maven | 54 passed=27Surefire+27Failsafe,5suites/9entries; overlaps full |
| Full clean Java25 Maven | 510 passed=389Surefire+121Failsafe,71fresh XML suites/12entries; zero failures/errors/skips; finished00:45:25+01:00,06:21 |
| Compose | Default single broker and opt-in HA isolation render checks pass |
| Scope / diff | Exactly7 authored paths; syntax and tracked/new-content whitespace checks pass; production/C018/default/other features unchanged |
| Final manual run | `/tmp/c019-20261203-manual-235106-final/`, PASSED |
| Replication | Both ReplicaSync=true/intended roles, NodeID435e2ecd-eeab-11f1-8572-da52f3809630 |
| Operator kill | 2026-12-02T23:53:46.025225UTC; primary exit137/no OOM/no restart |
| Activation / original observer reconnect | 0.971115s /62.232694s |
| Telemetry receipt resumes | 66.139811s; observer receipt timing, not a new-publication timestamp guarantee |
| Mission/process continuity | Mission83d7a42f-c5e2-40a7-af95-aecf3dde9c05 reaches(90,0); next09a9137c-4491-463d-8bfe-08fb00150da9 reaches(3,0),battery7; same robot container/start/PID641816,restarts0 |
| Pending Avro | JMSID `ID:973a3adf-eeab-11f1-8ccf-b6929cb36d74`, SHA256 `5a9b176d80977544c5c4ed66cb0dc59ef1ad650598a84f60fc68e97e36c022c5` unchanged |
| Replays | Three distinct mission/robot/sequence/trace post-send acknowledgments, final send/ack after completion; one observed acceptance/completion each |
| C005/C014 supplementary locks | Lower bounds3038/3014ms; recovery63.571115/63.649698s; real retries, stable identities/bytes/original deadline and scheduled delivery pass |
| DB-marker-loss replay | Simulated window settled with no extra delivery while finite duplicate cache retained |
| Tool behavior | 786 Docker reads; zero Docker infrastructure mutations; six current source/runtime hashes match recorded inputs |
| Session lock | Overlap rejected between helpers, after verification and after manual shutdown/audit; released only afterward |
| Preservation | All52 original containers/24 volumes retained; config/mount/restart policy/stable start time/stopped states preserved; all15 new containers stopped/all9 new volumes retained,total67/33; no unresolved resources |

The outbox probe uses real production stores/publishers/transactional proxies in
minimal Spring contexts. Its factory reset-on-exception is disabled to isolate
Artemis HA behavior as in C018; these observations are not full-service recovery
or lock-duration guarantees.

Raw evidence: result.json, synchronized/before-pause/before-kill/failover JSON,
replay-acknowledgments.json, robot-before/continuity JSON, combined broker/client/
robot/postgres logs, SQL and JMS/telemetry rows, input-hashes.json, commands.jsonl,
operator.history, operator-context.json, session-lock-proof.json,
manual-shutdown.json and shutdown-summary.json in the final evidence directory.
Summary `/tmp/c019-manual-live-summary.json`; global resource audit
`/tmp/c019-manual-preservation.json`. Ownership was inspected before manual stops.
No stale primary was resumed; authoritative backup data and all volumes retained.

Current test logs `/tmp/c019-manual-{safety,focused,full-verify}.log`; counts and
XML archives `/tmp/c019-manual-{focused,full}-counts.json` and `-reports/`.
Reactor inputs were unchanged during later standalone-probe timing corrections;
the final probe was separately compiled, safety-checked and live-executed. Current
Python test migration is recorded in `/tmp/c019-manual-test-migration.json`:
historical64 minus39 obsolete lifecycle tests, retaining25 useful tests plus13
new checks. Historical64 must not be reported as current simplified-harness coverage.
All historical successful evidence/directories and archived documentation remain.

Current failed iterations: `/tmp/c019-20261203-manual-233405/` failed the active
replay timing assertion with a short12-cell mission; `/tmp/c019-20261203-manual-234148-long/`
failed the unchanged90s destination window and saved the JVM assertion on stderr.
Both were manually stopped under their own session locks, all storage retained.
Final90-cell/180s destination/210s overall fixture corrects those test timing
assumptions; activation60s/reconnect+telemetry+DB recovery90s limits and strict
before/after deadline checks remain. Neither failed attempt is counted as a pass.

Focused command (same environment/native requirement as full above):

```bash
rtk proxy env JAVA_HOME=/run/current-system/sw/lib/openjdk \
  MAVEN_USER_HOME=/tmp/doserunner-maven DOSERUNNER_NATIVE_REQUIRED=true \
  JAVA_TOOL_OPTIONS=-Ddoserunner.sodium.lib=/nix/store/gaaqqkh7pvr85vh2vdclw8z2m4w1lq8q-libsodium-1.0.20/lib/libsodium.so \
  repowise distill ./mvnw -B -ntp -Dmaven.repo.local=/tmp/doserunner-maven/repository \
  -pl dispatch-service,order-service,robot-sim -am \
  -Dtest=SimulationFleetTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dit.test=ArtemisHaIT,DispatchMessagingIT,DispatchTimeoutIT,RobotSimulationIT \
  -Dfailsafe.failIfNoSpecifiedTests=false verify
```

C019 remains **in_progress pending independent review**. No production/C018/default
configuration changes, no other feature changes, no Git publication or C020.

---

# Historical C019 implementation and successful evidence (unchanged archive)

The following text describes earlier orchestration revisions, **not current
commands to execute**. Keep its original evidence, counts and limitations for
provenance. Use only the current manual runbook above for a new demonstration.

# C019 — Manual Artemis failover and mission continuity verification

C018 was independently approved with zero findings and published as
`20348034917ac725483e8e60edb819d9a79a2bb4` on `artemis/week2`. Its C004/C005/C006
prerequisites and C019's C018/C005/C006 prerequisites are passed in their separate
trackers. Partial C016/C017 stay unchanged. This feature changes test infrastructure
and documentation only; production fixes require approval.

## Scenarios and objective bounds

The runner accepts only an existing dedicated `doserunner-c018-*` or
`doserunner-c019-*` Compose project with two distinct project-owned persistent
instance volumes. It refuses an automatically restarting primary: a killed
primary must remain fenced while the backup is authoritative. The default
development project is never a fault target. Source and packaged-JAR SHA-256
fingerprints, container/volume inventories, exact command arguments and UTC
timestamps are captured outside Git. No secret values are written into commands.
It also refuses any pair whose backup logs show previous activation, before
starting a stopped primary. A refusal after the demonstration was verified
against unchanged broker states; this is not a failback implementation.

The runner never starts or restarts either broker. Entry requires an already-running,
unpaused, synchronized pair with no automatic container restarts, intended roles
and no backup activation history. Missing/unknown state, stopped brokers,
unsynchronized replicas or management errors reject the run before fixture launch;
there is no broker startup wait. Setup outside the runner must reach readiness first.
Authenticated management must show primary Active=true/Backup=false/ReplicaSync=true
and backup Active=false/Backup=true/ReplicaSync=true with matching nonempty NodeID.

An exclusive nonblocking OS lock for the project is acquired before preflight and
held through cleanup, diagnostics, preservation and result writing. Lock files live
under the private owned `/tmp/doserunner-c019-locks/` directory and are never unlinked;
process exit releases the kernel lock. An overlap rejects before reading broker state
or creating its evidence directory. Different projects use separate files. This is
local cooperative locking on this host, not distributed fencing or protection against
manual Docker operators; another OS user cannot bypass it with a separate per-user
namespace, since an inaccessible/unowned lock directory fails closed.

Docker identity, original process start time, config, mounts and restart policy are
revalidated after artifact preparation and before pause and kill. Replication/roles,
NodeID and backup history are rechecked. Before kill the primary must still be the
same running, intentionally paused process; its management value in `before-kill.json`
is cached because querying a paused JVM cannot succeed. Backup management is fresh.
`before-pause.json` records the fresh management read immediately before pausing.
Preflight rejection leaves the pair untouched; emergency cleanup still contains the
original verified broker IDs conservatively after a scenario or control failure.

1. Commit a persistent frozen Avro MissionCommand, then browse its original
   JMSMessageID and bytes without consuming it. Its synthetic `C019-PENDING`
   robot ID deliberately does not match the simulator selector. After takeover,
   consume it using the existing HA connection; require identical identity,
   payload SHA-256 and persistent delivery. This is distinct from the command
   already acknowledged for the moving robot.
2. Run the unmodified executable robot-sim Spring Boot JAR in its own Java 25
   container, using its production SimulationFleet, MissionCommandListener,
   SimulationConfiguration, TelemetryPublisher and caching connection factory.
   Use the C018 two-seed URL, unlimited reconnect and finite initial attempts.
   The test adds consumerWindowSize=0 to avoid prefetched evidence messages;
   it does not accelerate failure detection or change reconnect/TTL defaults.
   Observe R-01 at cells 1 and 2 on a
   12-cell mission, then pause only the isolated primary briefly. Movement is
   still governed by the production one-cell-per-second clock.
3. While the primary is paused, call the actual C005 and C014 transactional
   outbox relays against separately migrated schemas in a new isolated PostgreSQL
   16.16 container. Observe idle-in-transaction activity, locks held beyond the
   2000ms JMS call timeout, and competing transactions failing with SQLSTATE
   55P03 at a 500ms lock timeout. C014's concurrent relay must skip its locked
   row. A publication may block or fail and roll back; neither is assumed to
   settle successfully during broker unavailability.
   The outbox fixtures disable Spring's factory-level reconnect-on-exception
   reset to isolate Artemis HA reconnect/transaction behavior, matching the
   C018 lock probe. They use real transactional proxies and unchanged production
   stores/publishers/relays; their timings do not predict a full order/dispatch
   deployment's connection-factory recovery timing.
4. Execute `docker kill --signal KILL PRIMARY_ID` during the active mission.
   Require backup Active=true with the same NodeID within 60 seconds. Require
   the established observer connection's FAILOVER_COMPLETED event; keep the
   simulator process running; require unchanged container ID, start time and
   host PID, with RestartCount=0. The role-specific C018 healthcheck can
   report unhealthy after takeover, so actual management role is the criterion.
5. Require telemetry to resume within 90 seconds after the kill and reach cell
   12 without a backward step or skipped cell. Repeated telemetry at the same
   cell is permitted because JMS settlement can be uncertain. Battery and
   command sequence must remain consistent. Replay the same command before
   failure, after takeover and after completion with fresh JMS message IDs and
   no broker duplicate ID, so the simulator's own replay guard is exercised.
   Then send sequence 2 and require its destination at cell 3. The real listener
   logs must show mission/robot/sequence-specific acknowledgments for each replay,
   matching its unique trace token and occurring after that replay's send started.
   Active replays must be acknowledged before completion; the final replay's send
   and acknowledgment must follow the mission's completion. Missing final replay
   acknowledgment fails verification even if three earlier acknowledgments exist.
   Exactly one observed command acceptance and completion per tested mission is
   still required. `replay-acknowledgments.json` saves each send/JMS ID, matching
   listener log and acknowledgment timestamp.
6. Allow 90 seconds for interrupted outbox calls to settle. If they fail, require
   pending records and retry through the actual relay. Require unchanged Avro
   bytes, mission/sequence or timeout event identity and original deadline,
   persistent received command/event messages, sent markers and independently
   reacquirable database locks. Simulate the documented JMS-commit/DB-marker-loss
   window by clearing only the two new synthetic rows' sent markers; replay
   must settle and produce no additional messages while this broker's finite
   duplicate cache remains populated. This is a simulated DB failure window,
   not an atomic DB/JMS or exactly-once guarantee.

The orchestration deadline after backup activation is 150 seconds; individual
receive and wait assertions are also bounded. Failed runs retain diagnostics
and test resources. No unrelated queue is purged, database is reset, or volume
deleted. C005 fixtures stage synthetic immutable publications through the real
store; this harness does not repeat order validation, strategy selection or
order-service compensation. Those existing integration suites run separately.

## Independent review corrections

The first independent review required changes: one high, two medium and one low
finding in the Python runner. C019 remains **in_progress pending independent
re-review**; the earlier successful mission evidence did not approve the runner.

Cleanup now kills the primary and inspects its stopped/unpaused Docker state
before any other operation. It never issues `unpause` or `start` during cleanup.
If fencing or inspection is uncertain, it attempts to pause the primary, stops
the backup immediately, retries fencing, and reports any unconfirmed shutdown.
Every remaining shutdown is attempted even after another fails. This is local
test containment, not production partition fencing or a quorum guarantee; if
Docker control itself fails, inspect `cleanup.json` and keep the pair isolated.
Confirmed fixtures and persistent volumes are retained, including the
authoritative backup and stale primary. An ambiguous fixture start is retired
as described below. A success result is written only after cleanup and
preservation checks finish.

Container diagnostics are collected after shutdown attempts, with stdout and
stderr merged for `docker logs`; management JSON keeps its separate stdout.
Timeouts, nonzero subprocess exits and I/O failures during diagnostics are
recorded best effort in `cleanup.json` and cannot bypass shutdown or subsequent
log collection. Command timeouts/failures are also recorded in `commands.jsonl` when writable.
Transcript append/flush/close failures are best effort: subprocess stdout, return
codes and original exceptions are preserved. Failures accumulate in memory for
`cleanup.json`; they never block Docker control. If the cleanup report itself
cannot be written, shutdown and preservation still finish, the report is emitted
to stderr best effort, and the run fails instead of claiming complete evidence.

Java probe polling also checks monotonic deadlines before and after predicates,
including successful ones; sleep and telemetry receives use the remaining budget.
Standalone message receives reject results after their bound. Seven Docker-free
Java checks exercise immediate, expired and slow successful/false predicates and
immediate, expired and late receives. `C019ProbeSafety.java` is compiled and run
with the probe before any fixture launch, with results in `probe-safety.log`.

Polling checks the monotonic deadline before and after each predicate and after
the optional client check. A late successful predicate is rejected. Subprocess
timeouts and poll sleeps are capped by the remaining interval. The 60-second
backup-activation bound includes the kill command, rather than starting a new
60-second budget after it returns. These bounds cannot preempt an arbitrary
Python predicate, but any late result fails acceptance.

Fifteen Docker-free regression tests cover isolation and restart refusal, early
backup activation with a paused primary, failed fencing and subsequent cleanup,
unknown primary state, log timeouts/subprocess/I/O failures, actual stderr
capture including a JVM assertion string, command timeout recording, expired
and late-success polls, bounded sleep and remaining subprocess timeout.

## Launch ownership and uncertain outcomes

The second independent review found that a timed-out `docker run` could leave
a fixture outside the cleanup list. The corrected runner records all three
intended fixture names, roles, run UUID and ownership labels in `containers.json`
before any fixture creation. Names and the PostgreSQL volume include the UUID;
the volume must be absent from the baseline. Each fixture carries immutable
`io.doserunner.c019.run`, `.project` and `.role` Docker labels.

Launch uses `docker create` followed by ownership verification and `docker start`
by full container ID. A failed or timed-out create is never followed by start.
Cleanup reconciles attempted names for up to ten seconds each, retrying missing
containers and transient list/inspection failures. It requires the exact name,
all three labels, an ID outside the pre-run inventory, and the previously
recorded ID when known. A name, label or identity conflict is reported without
stopping or removing that container. The explicitly selected HA brokers remain
the separately authorized fault targets, verified by Compose ownership and ID;
no other pre-existing container is a cleanup target.

A create arriving within the reconciliation window is found and left stopped.
If it arrives later, it can only create a stopped container: no start was sent.
Absence at the deadline cannot prove that a daemon request was cancelled, so it
is reported as an unresolved shutdown error, with its name/labels in
`cleanup.json`. The runner does not silently declare cleanup successful.

For an uncertain start, cleanup verifies ownership, attempts to stop the fixture
and independently checks its state. A stop timeout, nonzero exit or failed state
check cannot skip retirement. A normally launched fixture also gets this fallback
when a stopped state cannot be confirmed. Cleanup saves combined stdout/stderr
best effort, verifies ownership again,
then removes only that new full container ID using `docker rm --force` without
`-v`. Removal and final inspection have separate error boundaries: an ambiguous
removal is reconciled even if the CLI times out. Confirmed absence by both exact
name and recorded full ID retires the ID so a delayed start cannot restart it.
A renamed identity is unresolved, never silently treated as removed or targeted
under its new name. Ownership conflicts never authorize forced removal.
Persistent volumes remain. Ordinary successful fixtures and both broker
containers are retained after confirmed normal shutdown. Recovered operation
failures are recorded in `diagnosticErrors`; unresolved final states are recorded
in `shutdownErrors` and `unresolvedResources`. Remaining safe shutdown actions
still run.
Diagnostic errors never bypass retirement or subsequent cleanup. Success requires
no unresolved shutdown errors. Docker-control failure can still prevent confirmed
cleanup; the retained ownership ledger identifies what needs operator inspection.

The previous 29 Docker-free regressions included PostgreSQL/robot/probe start timeouts after
creation, create timeout with and without creation, delayed and too-late creation,
conflicting names/labels, pre-existing or replaced IDs, failed ownership inspection,
failed stop/removal, and diagnostic timeout during retirement. All original
primary fencing, best-effort diagnostics, stderr capture and strict timing
regressions remain. C019 stays **in_progress pending independent re-review**.

## Reproduction

Build with the Java 25 wrapper command recorded below. The runner extracts the
three executable JARs' own production classes/libraries and compiles the
standalone assertion probe without introducing a dependency or production API.

Use a fresh dedicated project whose pair is already running and synchronized:

```sh
rtk proxy env JAVA_HOME=/run/current-system/sw/lib/openjdk \
  python3 deploy/compose/c019/run-c019.py \
  --project doserunner-c019-NEW-RUN --evidence /tmp/c019-NEW-RUN
```

Choose a new lowercase evidence directory outside the repository. The pair's
cluster/user secrets are obtained internally from its configuration, not printed.
The runner validates the original Compose files without applying configuration
changes, never starts or restarts a broker, and creates new PostgreSQL, simulator
and probe containers on the same private network only after eligibility succeeds. No application profile or development image rollout.
The probe runs C005/C014 production stores, publishers and transactional relay
proxies in minimal Spring contexts. Robot-sim runs separately through `java -jar`,
with its own classpath and full application auto-configuration. Each database
schema uses only its owning module's unchanged Flyway migrations.

After a successful kill, **do not restart the stale primary to repeat this test**.
The backup volume is authoritative. Both broker containers are stopped, both
volumes and the test database are retained for inspection; no failback is
performed. Use a fresh isolated Compose project and fresh volumes for another
run, or separately approve and execute the controlled C018 recovery procedure.
For a new pair, choose unused ports and an explicit separate project:

```sh
export ARTEMIS_CLUSTER_PASSWORD="$(openssl rand -hex 24)"
rtk proxy env ARTEMIS_HA_PRIMARY_PORT=0 ARTEMIS_HA_BACKUP_PORT=0 \
  ARTEMIS_HA_PRIMARY_CONSOLE=0 ARTEMIS_HA_BACKUP_CONSOLE=0 \
  docker compose -p doserunner-c019-NEW-RUN \
  -f deploy/compose/docker-compose.yml -f deploy/compose/docker-compose.ha.yml \
  up -d --wait --wait-timeout 150 artemis artemis-backup
# Test-only fencing: first inspect the exact primary ID in this dedicated project.
rtk proxy docker update --restart=no PRIMARY_ID
rtk proxy env JAVA_HOME=/run/current-system/sw/lib/openjdk \
  python3 deploy/compose/c019/run-c019.py \
  --project doserunner-c019-NEW-RUN --evidence /tmp/c019-NEW-RUN
```

The uppercase placeholders must be replaced with lowercase run names and the
verified isolated container ID. Change restart policy only on this newly created
test primary; the C018 override's normal restart policy is not edited. Existing
failed-over projects are historical evidence and must remain stopped.

Full verification:

```sh
rtk proxy python3 -B deploy/compose/c019/test_runner.py
rtk proxy python3 deploy/compose/check-ha.py
rtk proxy env JAVA_HOME=/run/current-system/sw/lib/openjdk \
  MAVEN_USER_HOME=/tmp/doserunner-maven DOSERUNNER_NATIVE_REQUIRED=true \
  JAVA_TOOL_OPTIONS=-Ddoserunner.sodium.lib=/nix/store/gaaqqkh7pvr85vh2vdclw8z2m4w1lq8q-libsodium-1.0.20/lib/libsodium.so \
  repowise distill ./mvnw -B -ntp \
  -Dmaven.repo.local=/tmp/doserunner-maven/repository clean verify
rtk git diff --check
```

The focused regression command runs existing C005, C014, simulator and HA
integration suites plus simulator state-machine tests. These overlap the full
reactor result and are not additional reactor tests:

```sh
rtk proxy env JAVA_HOME=/run/current-system/sw/lib/openjdk \
  MAVEN_USER_HOME=/tmp/doserunner-maven DOSERUNNER_NATIVE_REQUIRED=true \
  JAVA_TOOL_OPTIONS=-Ddoserunner.sodium.lib=/nix/store/gaaqqkh7pvr85vh2vdclw8z2m4w1lq8q-libsodium-1.0.20/lib/libsodium.so \
  repowise distill ./mvnw -B -ntp \
  -Dmaven.repo.local=/tmp/doserunner-maven/repository \
  -pl dispatch-service,order-service,robot-sim -am \
  -Dtest=SimulationFleetTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dit.test=ArtemisHaIT,DispatchMessagingIT,DispatchTimeoutIT,RobotSimulationIT \
  -Dfailsafe.failIfNoSpecifiedTests=false verify
```

## Limits and review boundary

This is a single-host, two-node demonstration. It does not provide reliable
partition fencing, host-loss tolerance, production quorum, universal no-loss or
exactly-once execution. A successful observed transaction cannot settle all
possible JMS commit uncertainties; stable retry identities and consumer guards
remain necessary. Broker duplicate-cache eviction and simulator process restart
can invalidate the demonstrated replay protection. Telemetry v1 has no mission
field; correlation here uses its order/trace/JMS correlation headers and known
synthetic robot/sequence fixtures, not an invented schema field.

Unlimited reconnect can keep database locks and workers blocked well beyond
callTimeout. Both C005's coordination lock and C014's row lock must be measured;
successful recovery in this bounded fault does not impose a production upper
bound. Pausing the primary tests an unavailable broker; killing it is the
separate recorded failover event. No network partition or full-machine loss is
injected. Manual failback remains unexecuted/unverified. RobotLink 2.38.0/Java 11
connectivity is C018 evidence; its failover and actual ROS-container integration
are not claimed by this Java 25 simulator harness (C023 coordination remains).

Official version-specific references:
[Artemis 2.44 HA and replication](https://github.com/apache/activemq-artemis/blob/2.44.0/docs/user-manual/ha.adoc),
[client failover and transaction uncertainty](https://github.com/apache/activemq-artemis/blob/2.44.0/docs/user-manual/client-failover.adoc).

Execution evidence below records the demonstrated scenarios. Stop for independent
review after verification; no commit, push, merge, C020 or production fix is authorized.

## Executed evidence, 2026-12-02

The existing isolated C018 project was exercised first, with production simulator
classes in an integration context: `/tmp/c019-20261202-d/result.json` records
PASS, primary kill at 15:50:35.794551 UTC, backup activation in 0.666 seconds and
telemetry resumption in 66.199 seconds. The retained C018 backup is authoritative;
neither original volume was deleted or restored from the stale primary.

The final run used a fresh pair with the **same unchanged C018 Compose/Artemis
configuration**, because reusing the already failed pair would require failback.
It ran the actual executable robot-sim JAR in a separate container:

```sh
rtk proxy env JAVA_HOME=/run/current-system/sw/lib/openjdk \
  python3 deploy/compose/c019/run-c019.py \
  --project doserunner-c019-20261202-e --evidence /tmp/c019-20261202-e
```

`/tmp/c019-deployment-e.json` records the exact new-project Compose commands,
four Docker-assigned localhost probe ports and test-only primary restart fencing.
The final runner additionally has a tested pre-start guard refusing a previously
activated backup; `/tmp/c019-restart-guard.json` confirms refusal and byte-equal
before/after broker state without starting anything.

| Observation | Final packaged-application run |
| --- | --- |
| Primary kill | `2026-12-02T15:57:24.512390Z`, `docker kill --signal KILL 4ee531ca4cb8…`, exit 137, no OOM/restart |
| Pre-fault replication | Primary Active=true/ReplicaSync=true; backup Active=false/ReplicaSync=true |
| Shared NodeID | `a3637667-ee68-11f1-95e4-de111a58f4d8` |
| Backup activation | 0.711 seconds after kill, Active=true; ReplicaSync=false expected with primary gone |
| Existing client failover | FAILURE_DETECTED → FAILOVER_COMPLETED after 62.215 seconds, same connection ID |
| Telemetry resumption | 62.588 seconds after kill, next cell 3/battery 97 |
| Active mission complete | Cell 12/battery 88 after 71.699 seconds; no backward/skipped cell |
| Subsequent command | Seq 2 reached cell 3/battery 85, complete at 15:58:45.671 UTC |
| Robot process continuity | Container `e5bee1d82091…`, same host PID 220779 and start time 15:57:03.953438147 UTC, RestartCount=0 |
| C005/C014 lock observation | At least 3023/3027ms respectively; contenders timed out at 500ms; C014 skipped locked row |
| C005/C014 recovery | Pending after uncertain send; real relay retry committed unchanged bytes/identities; locks reacquired after 71.818/71.897 seconds |

Pending MissionCommand `9de08ce0-6090-49ce-828a-e526cfa0d9ca` retained
JMS ID `ID:0b785c3a-ee69-11f1-b7a2-8ab8ac87b4da` and SHA-256
`a843c45be553eb2e1183aff86554f2d462ef59bf5236cccdaf0257a52a1dccb8`.
The moving mission was `f954a926-edc1-45ee-ad38-d600f3af83df`, order
`d00d928f-051c-4971-b1e3-79c9dd9cab9a`, sequence 1. Follow-up mission
`9ed095a5-3624-44c5-af3c-59f36222edad` used sequence 2. All correlated telemetry
and duplicate-command messages retained trace/correlation
`c019-2bde4a50-72ea-4fe5-8d8a-aa27d8b04a3c`.

C005 outbox mission `8318198e-d7f0-429d-a092-40882b5cc95d`, order
`59181d81-3ff6-4a9f-87d3-d842d1c2f22b`, command sequence 1 retained command
SHA-256 `cd0cbaaae648d2754ea0434011ba1bbf5a28acfe4b6a93cd5afade0d71bd59dc`.
C014 timeout event `a5235d83-8704-4b29-812f-adb16169e1bd`, order
`82f33a89-51a5-4e16-9e07-5d494e0e2106` retained deadline
`2026-12-02T15:57:21.297Z` and payload SHA-256
`61d19d401b3efa416d446664c5229cb919a21be7f4dbde0af5ba49fb1e371f41`.
This fixture shortens scheduling to eight seconds; production remains 120 seconds
and is checked by the existing integration suite. Received outbox messages had
their original stable duplicate IDs. The simulated sent-marker loss replay
settled with no additional observed messages within the finite cache window.

Evidence directory `/tmp/c019-20261202-e/` contains `commands.jsonl`,
`synchronized.json`, `failover.json`, `result.json`, `robot-continuity.json`,
`input-hashes.json`, initial/final inventories, timestamps/handshake markers,
`primary.log`, `backup.log` and timestamped probe/robot/PostgreSQL logs. DB rows,
pg_stat_activity snapshots, hashes, JMS IDs and all 15 telemetry observations
are in the structured C019 log events. All 24 pre-existing container IDs at this
run's entry and all pre-existing volumes were retained. Test brokers, client,
robot and PostgreSQL were stopped; their volumes and containers remain for review.

The first preparation run lacked sandbox Docker access. A subsequent run stopped
before kill because its harness incorrectly required both interrupted sends to
remain blocked after sequential lock observations; a Java import ambiguity was
also corrected before fault execution. Successful d/e runs supersede those
preparation failures. Expected JMS errors/uncertain transactions in fault logs
are recorded outcomes, not hidden test failures. No production fix was required.

Focused Java 25 regression: **54 tests =27 Surefire +27 Failsafe**, five suites,
all nine selected reactor entries successful, zero failures/errors/skips.
Exact log/report reconciliation is in `/tmp/c019-focused-counts.json`, with
`/tmp/c019-focused.log` and `/tmp/c019-focused-reports/`. These overlap the full
reactor. Four Python isolation/unsafe-restart safety tests passed separately
(`/tmp/c019-runner-tests.log`); the six live scenarios are standalone integration
assertions and are not added to Maven's test count.

Full clean Java 25 verification passed **510 tests =389 Surefire +121 Failsafe**,
all **71 fresh XML suites** and **12 reactor entries**, with zero
failures/errors/skips. Completed `2026-12-02T17:05:50+01:00` in 6:20. Includes
eight required real libsodium tests and existing real broker/database/gRPC suites
for both strategy variants. Every log suite/count matches its current XML suite,
testcase elements and archived SHA-256. `/tmp/c019-full-verify.log`,
`/tmp/c019-full-counts.json` and `/tmp/c019-full-reports/` retain the result.
All 366 source/configuration fingerprints match `/tmp/c019-verified-source-hashes.json`;
the deployed artifacts used for the live run have their own saved input hashes.

Compose render regression, Python safety tests, `git diff --check` and whitespace
checks for new files passed. Local Repowise update reported already up to date;
original tracked instructions, AGENTS, Copilot and VS Code configuration were
preserved. The final inventory `/tmp/c019-preservation.json` confirms all **18
original container identities and four original volumes** remain, with both
failover pairs stopped. The database and new broker volumes remain intact; no
default development service was operated on. Week 1 tracker and every non-C019
Week 2 feature record are unchanged. C019 is **in_progress solely awaiting
independent review** of this verified test/documentation increment. No production
fix, hosted CI claim, Git publication, C020 or manual failback execution.


## Review correction live verification, 2026-12-02

All four independent review findings were corrected in `run-c019.py`, with
15 safety regressions in `test_runner.py`. C019 stays **in_progress pending
independent re-review**. No production business logic or C018 deployment
configuration changed.

The corrected runner passed the full standalone demonstration on fresh project
`doserunner-c019-20261202-fix`; exact deployment commands are in
`/tmp/c019-fix-deployment.json`:

```sh
rtk proxy env JAVA_HOME=/run/current-system/sw/lib/openjdk \
  python3 -B deploy/compose/c019/run-c019.py \
  --project doserunner-c019-20261202-fix --evidence /tmp/c019-20261202-fix
```

Before injection, both brokers reported completed replication with matching
NodeID `a09f6582-ee6e-11f1-8de7-def5af7d6062` and the intended active/passive roles.
The primary was killed at `2026-12-02T16:39:59.654578+00:00` (exit137/no OOM),
the backup activated in 0.661506s, the existing client reported
FAILOVER_COMPLETED in 62.185300s, and telemetry resumed in
62.668978s. The pending command retained its original JMS ID
and payload hash. Mission seq1 reached cell12, duplicate commands did not restart
execution, and seq2 reached cell3/battery85. The robot retained its container,
start time and host PID302447, RestartCount0.

C005/C014 locks were observed held at least3013/3016ms beyond callTimeout2000;
contenders timed out at500ms and C014 skipped its locked row. Recovery completed
in 71.863186/
71.930957s after kill. Actual retry
preserved stored identities/bytes/deadline, and sent-marker-loss replay settled
within the finite duplicate-cache window. These are the same bounded guarantees
and fixture limitations described above.

`/tmp/c019-20261202-fix/` retains the complete synchronized/failover/result JSON,
command timestamps, JVM/broker/DB logs with both output streams, structured
mission/SQL/telemetry identities, process continuity, source/JAR hashes and
inventories. `cleanup.json` contains empty `shutdownErrors` and
`diagnosticErrors`: primary fencing was confirmed before remaining shutdown;
both brokers and all three fixtures stopped. No container or volume was deleted.
The new backup is authoritative and its stale primary must not be restarted.
`/tmp/c019-fix-live-summary.json` extracts exact timings/identities for review.


Post-fix verification passed **15 Python safety tests**, **54 focused Java tests**
(27 Surefire +27 Failsafe, five suites/nine reactor entries), and **510 full clean
Java25 reactor tests** (389 Surefire +121 Failsafe, 71 suites/12 entries), all with
zero failures/errors/skips. Full verification finished
`2026-12-02T17:46:29+01:00` in6:35. Required real libsodium tests passed.
Every suite count and testcase set was reconciled with the successful log and
archived XML SHA-256. Focused54 overlap full510; Python/live assertions are separate.
The exact focused/full commands above were reused without changes. Logs are
`/tmp/c019-fix-focused-approved.log` and `/tmp/c019-fix-full-verify.log`, counts
`/tmp/c019-fix-{focused,full}-counts.json`, archived reports in corresponding
`/tmp/c019-fix-{focused,full}-reports/`; safety log
`/tmp/c019-fix-runner-tests.log`. The initial sandbox focused run lacked Docker
socket access; the approved-access rerun passed. No production fix was needed.

Compose default/HA regression and whitespace checks pass.
`/tmp/c019-fix-preservation.json` confirms all27 pre-existing containers and nine
volumes retained, unchanged configuration/mount identities/restart policies, and
no restart of previously running stable services. The five new test containers
are stopped, all three new volumes retained (32 containers/12 volumes total).
An unrelated Docker mount array changed order only; identity comparison passed.
Only the runner, its regressions, this document and C019's three local records
changed. C018 configuration, production code, contracts, Java probe and all other
feature records remain unchanged. Repowise update reported already up to date;
original instructions/configuration were preserved. No hosted CI, Git
publication, C020, partition test, Java11/ROS failover or manual failback execution.
**Stop for independent re-review; C019 remains in_progress.**


## Ownership correction live verification, 2026-12-02

Second independent review required the additional Medium launch-registration fix.
The corrected create/verify/start orchestration passed all live scenarios:

```sh
rtk proxy env JAVA_HOME=/run/current-system/sw/lib/openjdk \
  python3 -B deploy/compose/c019/run-c019.py \
  --project doserunner-c019-20261202-owned --evidence /tmp/c019-20261202-owned
```

The fresh pair uses unchanged C018 Compose configuration, new separate volumes
and ephemeral localhost probe ports; exact deployment commands are in
`/tmp/c019-own-deployment.json`. Both brokers completed replication with intended
roles and matching NodeID `94e5b340-ee72-11f1-b561-9abd0863f278` before the
primary kill at `2026-12-02T17:06:25.232421+00:00` (exit137/no OOM).
Backup activation was 0.719854s, original connection failover
62.186448s, and telemetry resumption 62.657674s.
The pending Avro command retained its JMS ID/hash; seq1 reached cell12, replay
deliveries did not restart execution, and seq2 reached cell3/battery85. Robot
container/start/PID360261 stayed unchanged, RestartCount0. C005/C014 locks
were held at least3019/3026ms, and recovered in
71.923745/72.015340s;
real retries and sent-marker-loss replay preserved stored identity/bytes/deadline.

Run UUID `a8af407bc0254bf98cfdcd5562291362` is recorded in every fixture name
and all three ownership labels. `/tmp/c019-own-ownership-inspect.json` independently
confirms the actual three IDs/names/labels, exclusion from the run baseline and
stopped state. `containers.json` and `cleanup.json` agree: all three are stopped,
with zero shutdown or diagnostic errors. Normal successful fixtures and both
brokers were retained, along with all volumes. The backup is authoritative;
**do not restart its stale primary**.

`/tmp/c019-20261202-owned/` retains exact create/inspect/start/stop commands,
UTC timestamps, ownership ledger, synchronization/activation/result/process
JSON, combined stdout/stderr broker/client/DB logs, SQL activity and publication
rows, Avro identities/hashes, telemetry and source/JAR hashes.
`/tmp/c019-own-live-summary.json` extracts the measured values and identities.
The **29 safety regressions** passed separately (`/tmp/c019-own-safety.log`);
ambiguous-launch and daemon-error branches are Docker-free regressions, not
additional live fault injections or Maven tests. C019 remains **in_progress
pending independent re-review**; no Git publication, C020 or manual failback.


Full clean Java25 verification after the ownership correction passed **510 tests
=389 Surefire +121 Failsafe**, all **71 fresh XML suites/12 reactor entries**, zero
failures/errors/skips. Completed `2026-12-02T18:13:07+01:00` in6:22, including
required real libsodium. The exact full command in Reproduction was reused.
Every suite/testcase count matches the successful log and archived report hash:
`/tmp/c019-own-full-verify.log`, `/tmp/c019-own-full-counts.json` and
`/tmp/c019-own-full-reports/`. No separate focused rerun was necessary; those
suites are included in this full total. The 29 Python tests and standalone live
scenario assertions remain separate counts.

Compose default/HA validation and whitespace checks passed. The read-only final
audit `/tmp/c019-own-preservation.json` confirms **all32 original containers and
12 original volumes retained**, unchanged original configuration/mount identities/
restart policies, and no restart of previously running stable services. Five new
containers are stopped and three new volumes retained, total37containers/15volumes.
Normal successful fixtures were retained; ambiguous-start retirement is covered
by Docker-free tests. C018/default deployment, production logic/contracts and the
Java probe are unchanged. Both trackers remain separate, all non-C019 records
unchanged, C019 **in_progress pending independent re-review**. Repowise update
reported already up to date; original instruction/configuration bytes preserved.
No hosted CI, Git publication, C020, failback, partition or Java11/ROS failover
execution. Keep every stale primary stopped.


## Cleanup lifecycle audit and remaining Medium corrections

Both remaining Medium findings were reproduced against the saved pre-fix runner:
a failed stop skipped uncertain-start retirement, and a transcript permission
error replaced successful subprocess output and blocked ownership reconciliation.
The corrections above give stop, state inspection, fresh ownership verification,
forced retirement and final absence verification independent error boundaries.
Recovered operation errors are diagnostic; unconfirmed terminal states are shutdown
errors with full identity in `unresolvedResources`. Failed retirement never
silently claims success. Primary fencing still precedes all fixture work; cleanup
never sends start or unpause. An unconfirmed backup stop gets an independent kill
attempt and final state check, without resuming the primary.

The audit also corrected preservation evidence collection: an inventory failure
no longer skips the separate volume inventory or each fixture's final evidence,
and those checks still run when shutdown reports errors. The revised retirement
reconciliation checks the recorded ID as well as its name, so a renamed ID cannot
be mistaken for absence after an ambiguous removal. Transient nonzero inspection
failures now receive the existing bounded reconciliation retry. Registry, log and
evidence permission errors cannot skip remaining resource operations. Each evidence failure is reported separately. If filesystem permissions
prevent `cleanup.json`, the report falls back to stderr and the run fails after
all cleanup; no software can guarantee writing evidence to an unwritable medium.
All persistent volumes remain retained, including after forced fixture retirement.

Regression coverage includes stop timeout/nonzero/OSError with ambiguous start,
combined stop/removal failure, successful daemon removal followed by CLI timeout,
fresh ownership loss, renamed IDs, transient/persistent inspection failures,
transcript I/O errors preserving successful output/nonzero/original exceptions,
closed stderr, log/registry/report permission errors, independent inventories and
state-evidence collection, backup-stop fallback and unresolved broker reporting.
The earlier fencing, launch ownership, combined streams and deadline regressions
remain in the same Docker-free suite. Live verification results follow below.


## Final cleanup correction verification, 2026-12-02

The final suite passed **45 Docker-free safety tests**, including all previous 29
and the two reproduced Medium findings. Failure branches use mocks; no error
branch was injected into development services. The baseline reproductions are
saved in `/tmp/c019-finalfix-before-regressions.log`; final safety results are in
`/tmp/c019-finalfix-safety.log`.

Full clean Java 25 Maven verify with required real libsodium passed **510 tests**:
389 Surefire + 121 Failsafe, 71 fresh XML suites, all 12 reactor entries, zero
failures, errors or skips. It finished at `2026-12-02T23:44:59+01:00` in 6:23.
Suite and testcase counts, zero failure/error/skipped elements, log summaries and
archived report hashes were reconciled. Evidence:
`/tmp/c019-finalfix-full-verify.log`, `/tmp/c019-finalfix-full-counts.json`, and
`/tmp/c019-finalfix-full-reports/`. Relevant integration suites are included in
that total; no separate focused or standalone Java 11 rerun is claimed. Default
and HA Compose rendering, Python syntax, `git diff --check` and new-file whitespace
checks pass. No hosted CI was run.

The exact final runner revision passed the live scenario:

```sh
rtk proxy env JAVA_HOME=/run/current-system/sw/lib/openjdk \
  python3 -B deploy/compose/c019/run-c019.py \
  --project doserunner-c019-20261202-final --evidence /tmp/c019-20261202-final
```

The pair uses unchanged C018 Compose configuration, new separate volumes and
four ephemeral localhost ports. Both brokers showed completed replication and
matching NodeID `03c28199-eea1-11f1-899f-5e59f748df28` with intended roles before
primary kill at `2026-12-02T22:38:43.147411+00:00` (exit 137, no OOM).
Backup activation took 0.688144s, the original observer reconnected in 41.285061s,
and robot telemetry resumed in 62.570816s. Sequence 1 reached cell 12; sequence 2
reached cell 3 with battery 85. Actual replay acknowledgments showed no observed
re-execution; the robot retained its container, start time and PID 449644 with
RestartCount=0.

The pending Avro command retained JMSMessageID
`ID:1b85b9ea-eea1-11f1-80dd-da1c600b410d` and payload SHA-256
`183b9a552945ef63bd5f9febd3c5c0b2092463a3c6c76b8861f5d6ce5679ec7a`.
C005/C014 locks were held at least 3014/3017ms and recovered in
71.732998/71.802995s. Real retries preserved identities, bytes and deadline;
the simulated sent-marker-loss replay passed within the finite duplicate cache.
These observations do not establish atomic DB/JMS settlement or exactly-once
execution.

Run UUID `8a4ee7b343304115afac92cf8bee179c` names, labels and full IDs were
verified against actual Docker inspection, the ledger and baseline. All three
fixtures stopped normally; `cleanup.json` has empty shutdownErrors,
diagnosticErrors and unresolvedResources. The recorded runner hash matches the
final file. Exact commands, timestamps, combined logs, SQL, telemetry and message
identities are retained in `/tmp/c019-20261202-final/`; see also
`/tmp/c019-finalfix-final-deployment.json`, `/tmp/c019-finalfix-live-summary.json`,
and `/tmp/c019-finalfix-ownership-inspect.json`.

An intermediate revision also passed at `/tmp/c019-20261202-cleanup/`, with
0.791079s activation and 62.286422s telemetry recovery. Two audit fixes were added
while that run was executing; the second fresh run above verifies the final
runner and supersedes it. Neither pair was restarted after failover.

`/tmp/c019-finalfix-preservation.json` verifies all 37 original containers and
15 original volumes remain, with unchanged original configuration, mount
identities and restart policies. Initially stable running services retain their
start times. Both runs' ten new containers are stopped; all six new volumes are
retained, for totals of 47 containers and 21 volumes. Backup data is authoritative;
**all failed primaries are stale and must remain stopped**.

Only six authored paths changed: runner, tests, this document, Week 2 C019
evidence, progress and handoff. Java probe, C018/default configuration, production
logic, contracts, Week 1 and every other Week 2 feature record remain unchanged.
Repowise distill updated its generated session cache; original instructions and
configuration bytes are preserved. Demo-only split-brain/quorum/host-loss limits,
uncertain JMS outcomes, prolonged locks, finite duplicate cache and volatile
simulator history remain. Manual failback, partitions and Java 11/ROS failover are
unverified; actual ROS/host coordination remains C023. No commit, push, merge or
C020. **C019 remains in_progress pending independent re-review.**


## Four additional review findings corrected, 2026-12-03

The independent review required two High, one Medium and one Low correction:
uncertain broker starts, overlapping runs, aggregate replay evidence and Java
late-success polling. The runner's direct broker start calls are removed. Only
new ownership-verified test fixtures can be started. The project lock protects
preflight through cleanup, and stale identity, process, configuration, readiness
or history observations reject progression before fault injection. An overlap
cannot reach preflight or cleanup for another run's brokers.

Unique replay trace tokens supplement the unchanged Avro command bodies and
mission/sequence identities. The actual production listener's existing log is
the acknowledgment source; no production logging or business logic changed.
Positive replay acknowledgment and no-reexecution assertions are separate checks.
The Java deadline correction applies to polling, telemetry receives and standalone
message receives. Existing primary-first fencing, uncertain fixture ownership,
independent cleanup, transcript error handling, merged diagnostics and strict
Python deadlines remain intact.

Lifecycle audit: all ownership intent is recorded before create; pair ownership
starts before preflight and remains through every finally/error path. Preflight
failures issue no broker mutations. Scenario failures enter the existing safe
cleanup. Diagnostic/filesystem/subprocess failures cannot skip remaining safe
shutdowns; unknown state remains an explicit failure. Fresh ownership remains a
prerequisite for forced fixture retirement, and no volume deletion is introduced.
An unresolved late create remains a failure under the existing strict reconciliation
cutoff policy. These are local demo controls, not production quorum/fencing.

The final Python safety suite contains 64 distinct cases, including all previous
45 and cross-process lock contention, different-pair independence, held-lock cleanup,
permission/symlink rejection, stopped/ambiguous/unready brokers, stale identity and
process snapshots, and mission-specific replay evidence failures. Java safety has
seven separate checks; it is not part of the Maven reactor count. Focused Maven
verification passed 54 tests (27 Surefire + 27 Failsafe, five suites/nine entries),
zero failures/errors/skips, and overlaps the full reactor result. Evidence:
`/tmp/c019-lifecycle-safety.log`, `/tmp/c019-lifecycle-focused-approved.log`,
`/tmp/c019-lifecycle-focused-counts.json` and `/tmp/c019-lifecycle-focused-reports/`.
Final live/full verification results follow below.


## Approved lifecycle corrections: final verification, 2026-12-03

The final suite passed **64 distinct Python safety tests** (all previous 45 plus
19 new cases) and **seven Java polling/receive checks**, with zero failures.
The Java checks ran against the current probe before any fixture launch; they
are separate from Maven's count. Logs: `/tmp/c019-lifecycle-safety.log` and
`/tmp/c019-20261203-lifecycle/probe-safety.log`.

Focused Java 25 verification passed **54 tests**: 27 Surefire + 27 Failsafe,
five suites and all nine selected reactor entries, zero failures/errors/skips.
Full clean Java 25 Maven verify passed **510 tests**: 389 Surefire + 121 Failsafe,
71 fresh XML suites and all 12 entries, zero failures/errors/skips. Required real
libsodium checks ran. Full verification finished at `2026-12-03T00:15:15+01:00`
in 6:22. Counts, testcase elements, zero failure elements, log summaries and
archived/current report hashes were reconciled. Focused tests overlap full.
Evidence is in `/tmp/c019-lifecycle-focused-approved.log`,
`/tmp/c019-lifecycle-full-verify.log`, corresponding `-counts.json` and `-reports/`
paths. Default/HA Compose rendering, Python syntax and diff/whitespace checks pass.
No hosted CI was run.

The exact final runner/probe/safety inputs passed the live demonstration:

```sh
rtk proxy env JAVA_HOME=/run/current-system/sw/lib/openjdk \
  python3 -B deploy/compose/c019/run-c019.py \
  --project doserunner-c019-20261203-lifecycle \
  --evidence /tmp/c019-20261203-lifecycle
```

This fresh pair used unchanged C018 Compose files, new separate volumes and
four ephemeral localhost ports. Completed synchronization, intended roles and
NodeID `02e3bda2-eea5-11f1-a242-ea8099514552` were verified before primary kill
at `2026-12-02T23:08:19.740618+00:00` (exit 137, no OOM). Backup activation took
0.771807s, original observer reconnect 62.197574s and telemetry recovery
64.234892s. The pending committed Avro command retained its original JMS ID and
bytes. Sequence 1 reached cell 12; sequence 2 reached cell 3/battery 85. Robot
container, process start and PID 521151 remained unchanged, RestartCount=0.

All three replay sends have matching mission/robot/sequence/trace acknowledgments
in `replay-acknowledgments.json`. The completed replay send at
`23:09:37.814739548Z` was followed by its acknowledgment at `23:09:37.825123Z`,
after mission completion. Earlier acknowledgments cannot satisfy this check.
C005/C014 locks were held at least 3026/3028ms and recovered in
73.386693/73.454321s. Real retries preserved stored identities, bytes and deadline;
the simulated sent-marker-loss replay settled within the finite duplicate cache.
This does not establish atomic DB/JMS transactions or exactly-once delivery.

Cleanup reports no shutdown, diagnostic or unresolved-resource errors. The
command audit shows exactly three starts, all for newly owned fixtures, and
zero broker starts. A real second invocation was rejected before preflight or
evidence creation. After cleanup, another invocation rejected the stopped pair
using only read commands; before/after broker inspections match after normalizing
mount-array order. Evidence: `/tmp/c019-lifecycle-overlap-rejection.json` and
`/tmp/c019-lifecycle-stopped-rejection.json`.

Exact setup commands are in `/tmp/c019-lifecycle-deployment.json`; the live
summary and actual ownership audit are `/tmp/c019-lifecycle-live-summary.json`
and `/tmp/c019-lifecycle-ownership-inspect.json`. The live directory retains
`pair-lock.json`, `before-pause.json`, `before-kill.json`, `probe-safety.log`,
replay acknowledgments, full commands/UTC logs, SQL, telemetry, message identities
and input hashes. Current verification source hashes match the executed inputs.

`/tmp/c019-lifecycle-preservation.json` confirms all **47 original containers and
21 persistent volumes** remain, with unchanged configuration, mount/restart
identities and initially stable service start times. Five new containers are
stopped and three new volumes retained, for totals of 52 and 24. The initial
inventory also captured two Testcontainers fixtures and one temporary volume
created by this turn's authorized focused run; they were normally removed by
those tests and are separately identified in
`/tmp/c019-lifecycle-focused-temporary-resources.json`.

Eight authored paths changed: runner, probe, new Java safety helper, Python tests,
this document and C019's three local records. Production code, C018/default
configuration, contracts, Week 1 and all other Week 2 records remain unchanged.
Required Repowise tooling updated its generated session cache; instructions and
configuration were preserved. **The backup is authoritative and the primary is
stale: keep both stopped and never automatically restart a failed pair.**
Demo-only split-brain/quorum/host-loss limitations, uncertain JMS outcomes,
prolonged database locks, finite duplicate cache and volatile simulator history
remain. Manual failback, Java 11/ROS failover and actual ROS/host integration
remain unverified/deferred to C023. **C019 remains in_progress pending independent
re-review.** No commit, push, merge or C020.
