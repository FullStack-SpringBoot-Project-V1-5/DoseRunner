# C018 — Artemis replicated primary/backup HA configuration

## Approved implementation, 2026-12-02

Wassim approved all seven decisions below, with HA opt-in and isolated, finite
initial connection attempts, actual synchronization verification and DB-lock
observation. Host/external ROS HA connectivity is deferred to C023. The historical
approval-pending wording below is superseded by this approval only for C018.
No C019 demonstration, live development rollout or Git publication is authorized.

### Deployment and clients

`docker-compose.ha.yml` is an explicit override of the unchanged default Compose
file. It selects project `doserunner-ha`; always use a separate explicit `-p` too.
Only the two brokers run by default. Other services require profile `applications`,
have no published host ports, retain their existing environment/settings, and
wait for the healthy primary AND synchronized passive backup. PostgreSQL and
custody volumes are project-scoped; no external/shared volume names are specified.
Do not point this project at the existing development project's network/storage.

Compose >=2.24.4 is required for `!override`/`!reset` (tested with 5.4.0). Primary
and backup each mount a different named volume at `/var/lib/artemis-instance`.
`start-ha-broker.sh` inserts `ha.xml` into a generated copy of canonical
`broker.xml`; it does not modify the canonical file. The existing startup wrapper
then handles fresh/existing instances. Authentication files survive restarts;
changing ARTEMIS_USER/PASSWORD does not change existing credentials. Both brokers
must use the same separate cluster secret; its XML-safe alphabet is validated.
The HA policy is replication primary/backup, group `doserunner-ha`, static
connectors, load balancing OFF, 30s initial sync timeout, primary
check-for-active-server=true and backup allow-failback=false. Quorum sizing and
vote-on-replication-failure remain at their defaults.

From the repository root, for a NEW isolated demo only:

```sh
# Keep this secret stable for the pair's lifetime; store securely for later restarts.
export ARTEMIS_CLUSTER_PASSWORD="$(openssl rand -hex 24)"
rtk proxy python3 deploy/compose/check-ha.py
rtk proxy docker compose -p doserunner-ha-demo \
  -f deploy/compose/docker-compose.yml -f deploy/compose/docker-compose.ha.yml config -q
rtk proxy docker compose -p doserunner-ha-demo \
  -f deploy/compose/docker-compose.yml -f deploy/compose/docker-compose.ha.yml \
  up -d --wait --wait-timeout 150 artemis artemis-backup
```

Console/probe ports bind localhost only: primary 62616/8261, backup 62617/8262.
The four ARTEMIS_HA_* port variables in the override allow conflict-free ports.
These host ports do not constitute host-client HA support: the broker advertises
`artemis:61616` / `artemis-backup:61616` on the private Compose network. Clients
must join that network. The optional application profile supplies all five
service environments with this URL:

```text
(tcp://artemis:61616,tcp://artemis-backup:61616)?ha=true&reconnectAttempts=-1&initialConnectAttempts=0&callTimeout=2000
```

Do not launch the whole application profile as part of C018 verification. Its
native routing, authentication fixtures, database initialization and teammate
integration remain their existing tasks. No teammate business source changed.
The owned dispatch/simulator local defaults enable HA/reconnect with finite
initial attempts, still targeting the existing localhost broker. The default
single-broker Compose environment intentionally stays `tcp://artemis:61616`.
RobotLink keeps its caller-owned factory/API, Java 11 artifacts and 2.38.0 client.
Actual ROS-container integration and external advertised addresses belong to C023.

### Readiness, partitions and transaction uncertainty

`health-ha.sh` authenticates to the local Jolokia endpoint with a 3s request
timeout. It requires the primary's Active=true; the backup must have Active=false
AND ReplicaSync=true. Primary can become healthy before its replica exists, so
the backup gate is mandatory for initial HA readiness. The actual Compose pair
reported matching NodeID, primary Active=true/Backup=false/ReplicaSync=true and
backup Active=false/Backup=true/ReplicaSync=true. TCP availability/container
health alone is not accepted as synchronization evidence.

These role checks describe the intended synchronized pair, not generic process
liveness. After takeover they may report a degraded/unhealthy pair; Docker does
not restart a container merely because its healthcheck fails. C019 must observe
actual active roles and client behavior rather than treating health status as
the failover oracle. A closed passive JMS acceptor is expected.

This is a two-node, same-host demo with no external fencing. It cannot guarantee
partition safety or survive loss of the host/storage. check-for-active-server
helps restart detection but cannot resolve an isolated network partition. Do not
set quorum-size=1 and call that protection. A real partition-safe deployment
requires an approved external lock manager or larger quorum topology.

Unlimited reconnect is after a successful connection; initialConnectAttempts=0
means one initial attempt. Cold-start/authentication failures remain visible.
Retries can wait beyond callTimeout while failover/reconnect is in progress.
In the measured C005 test, pausing a disposable broker while a real outbox
publication waited held `dispatch_message_lock` for at least 3034ms; a competing
transaction hit its 500ms lock timeout. The test observes idle-in-transaction via
pg_stat_activity, resumes the broker, settles/retries the stable publication and
verifies pending work clears. The full verification records fresh timings.
This uses accelerated failure detection only in the test, not production tuning.
C014 also retains its DB row lock while its suspended-DB-synchronization publisher
waits; that duration was inspected in source, not separately measured here.

No DB/JMS atomicity or exactly-once guarantee is added. A broker commit followed
by lost response/DB rollback can leave publication uncertain. C005/C014 retry
stable stored bytes/IDs; broker suppression has finite cache retention. JMS can
roll back a transaction during recovery, and an unacknowledged command can
redeliver. RobotLink still retires a link on uncertain settlement and requires
caller reconciliation. Simulator active/waiting state and replay history remain
volatile. A paused broker in a synthetic lock test is not the C019 mission-kill
demonstration, and no mission continuity/failover success is claimed.

### Controlled manual failback — procedure, not executed

Automatic failback stays disabled. Never restart a stale primary and assume its
data is authoritative; after takeover, the active backup normally has newer data.
For a controlled maintenance-window return to the original roles:

1. Stop application producers/consumers for this isolated project, let in-flight
   work settle where possible, and record unresolved DB/JMS outcomes. Identify
   the last active node from management/logs and record its node ID. Fence the
   other node; if both accepted writes during a partition, stop and reconcile
   divergent data before any restore. There is no automatic journal merge.
2. Stop both brokers, passive/stale first, authoritative last. Record volume IDs
   and take protected OFFLINE snapshots of both complete instance volumes,
   including credentials, bindings, journal, paging and large-message data.
   Do not copy a running journal, delete a volume or overwrite the stale copy.
3. Restore the authoritative complete-instance snapshot into a NEW primary
   recovery volume, preserving the original primary volume and both snapshots.
   Use an explicit maintenance Compose override replacing only the primary's
   instance mount with that new volume. Verify ownership/permissions and retain
   the existing users/roles and cluster secret. This is a deliberate offline
   restore; it is not performed by C018 scripts or an automatic startup action.
4. Start only the primary from the restored latest data with the normal primary
   HA policy. Its launcher regenerates role configuration without recreating
   existing credentials. Verify authentication, Active=true and the expected
   node ID/queue inventory. Leave application clients stopped.
5. Start the backup with its own separate volume and normal backup policy.
   Wait for Active=false and ReplicaSync=true, matching node IDs and primary
   ReplicaSync=true; retain completion logs. Never attach both to one volume.
6. Run isolated persistent Avro/scheduled probes and reconcile uncertain outbox
   state before resuming clients. Record the recovery volume/authority choice.
   Leave allow-failback=false. Keep original volumes/snapshots until operators
   explicitly approve retirement. If readiness/identity fails, stop both and
   investigate using the preserved authoritative snapshot; do not guess roles.

This conservative offline restore avoids depending on untested live failback or
assuming allow-failback can be changed dynamically. Its execution and live
failover/mission continuity validation remain future operator/C019 work.

For normal C018 test shutdown, stop only this project's backup, then primary.
Keep its named volumes; never use `down -v`, prune or `--renew-anon-volumes`.
Selecting the original Compose deployment is configuration rollback, not message
migration: messages produced on HA storage do not appear in the old broker.

### Verification commands

Use docs/VERIFICATION.md's Java 25 environment and Docker permission. The root
HA test uses the actual packaged 2.53.0 client in a Java 25 container on the private
HA network; standalone verification uses actual Java 11 and client 2.38.0.

```sh
export JAVA_HOME=/run/current-system/sw/lib/openjdk
export MAVEN_USER_HOME=/tmp/doserunner-maven
rtk proxy python3 deploy/compose/check-ha.py
rtk proxy ./mvnw -B -ntp -Dmaven.repo.local=/tmp/doserunner-maven/repository \
  -pl dispatch-service -am -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dit.test=ArtemisHaIT,ArtemisBrokerIT,DispatchMessagingIT verify
rtk proxy ./mvnw -B -ntp -Dmaven.repo.local=/tmp/doserunner-maven/repository \
  -f robot-sim/robot-link/pom.xml clean verify
# Supply the host's real libsodium path; required native tests must not be skipped.
export DOSERUNNER_NATIVE_REQUIRED=true
export JAVA_TOOL_OPTIONS=-Ddoserunner.sodium.lib=/nix/store/gaaqqkh7pvr85vh2vdclw8z2m4w1lq8q-libsodium-1.0.20/lib/libsodium.so
rtk proxy ./mvnw -B -ntp -Dmaven.repo.local=/tmp/doserunner-maven/repository clean verify
rtk git diff --check
```

Fresh verification completed 2026-12-02: full root clean verify **510 tests**
(389 Surefire +121 Failsafe), all 12 reactor entries successful, 71 XML suites;
standalone RobotLink clean verify **26 tests** (7+19). All zero failures/errors/
skips. Root includes 8 required real libsodium tests. Detailed commands, timings,
artifacts and limits are recorded in the C018 tracker/progress/handoff.
Tests start disposable brokers/databases and synthetic data only. Cold restart
stops backup before primary, closes clients, and restarts primary before backup;
it does not exercise live failover. Test URLs keep bounded negative cases.

## Historical preflight, 2026-12-02 — subsequently approved

Branch `artemis/week2`, HEAD/local upstream
`cae5aed6c1d55fe2e150416809fbb720e0cae906`. No tracked changes at entry;
existing untracked harness/configuration is preserved. C004/C005/C006 are passed
in the Week 1 tracker. C016/C017 remain partial and in_progress. This document is
a proposal, not an accepted architecture decision or completed HA implementation.

### Inspected baseline

- `deploy/artemis/broker.xml`: Artemis persistence enabled, ASYNCIO journal,
  distinct paging/bindings/journal/large-message directories, datasync enabled;
  no HA policy, connectors or cluster connection. Preserve all protocol acceptors,
  amq permissions, five addresses/seven queues, OrderValidated queue filter,
  retry limit 3 with 1s/2s backoff, DLQ/expiry and scheduled delivery support.
- `start-broker.sh` and the actual stopped development container's
  `/docker-run.sh`: wrapper refreshes broker.xml on existing instances; image
  creates credentials/copies overrides only on first initialization. Reuse this
  lifecycle and preserve existing authentication files. Cluster authentication
  must use a separate shared configurable secret, not Artemis's default secret.
- Compose pins `apache/activemq-artemis:2.44.0`; cached image digest
  `sha256:0305c26f19eda00c0506d0953cfe265600a72ac1b17f7934412120c01a595cff`.
  Existing Artemis instance uses anonymous volume
  `72580a614d79b9eebc5a36c47cf30aae93391172b73d716a610406888523ebdf`.
  It must not be attached to the new pair or migrated in this task.
- Root Spring Boot 4.1.2 BOM manages Artemis client 2.53.0. Standalone RobotLink
  uses Jakarta Artemis 2.38.0, Avro 1.12.2 and Java release 11; it is outside the
  root reactor. Retain these versions and test both client families with the pair.
- Shared Compose URL is `tcp://artemis:61616` for all service environments.
  Dispatch and order local defaults are `tcp://localhost:61616`; simulator local
  default adds `callTimeout=2000&reconnectAttempts=0`. Custody has no explicit
  application YAML Artemis URL. RobotLink accepts a caller-owned factory; its
  example accepts the URL argument. No other production URL/factory override was
  found in Java/YAML/properties/shell source. Test URLs intentionally use isolated
  mapped ports and often disable reconnect for bounded failure tests.
- C005 `OutboxRelay` retains its DB transaction/coordination lock while publishing
  the immutable persistent assigned/command pair in a local JMS transaction,
  then marks the row sent. C014's order relay suspends DB synchronization for its
  local JMS commit, preserving original bytes, duplicate ID and absolute deadline.
  Both have separate DB/JMS commits and finite broker duplicate-cache limits.
  Unlimited client reconnect can keep a publishing worker waiting and hold its
  DB locks longer; it does not make these commits atomic.
- C006 listener uses transacted JMS; accepted commands/replay history are volatile.
  Telemetry retries failed publication after 1/2/4/8 seconds, advancing movement
  only after success. C007 has explicit settlement: commit/rollback uncertainty
  retires the link; caller reconciliation remains required even with an HA factory.
  No new mission recovery or automatic retry of uncertain settlement is proposed.
- Read-only Docker inspection: development broker/PostgreSQL are stopped,
  dispatch is restarting, simulator unhealthy; custody/order/identity healthy.
  Five existing application container identities recorded; no service was started,
  stopped, recreated or consumed from. These existing conditions are not C018 results.

### Decision batch — approve or amend before configuration

1. **Topology/version:** retain 2.44.0 on both brokers, one primary/one passive
   backup with network replication, matching group-name and static cluster
   connectors. Use supported `<ha-policy><replication><primary>` / `<backup>`
   syntax. Set cluster message-load-balancing OFF; this pair serves one logical
   broker, not two independent message-routing destinations. Preserve the
   canonical application/security policies on both nodes.
2. **Quorum:** accept a two-node demonstration with no production partition-safety
   claim. Retain default quorum sizing and vote-on-replication-failure=false;
   do not fake a majority with quorum-size=1 or add an arbitrary ping witness.
   A partition may permit two active brokers; same-host Compose also cannot
   survive host/disk failure. Proper fencing needs an external lock-manager
   service or a larger topology (Artemis documents at least three HA pairs for
   reliable broker quorum). Adding either is a separate scope decision.
3. **Deployment/storage:** add opt-in HA Compose configuration; keep the default
   single-broker deployment. Use an isolated project/network and two new named
   instance volumes covering the full instance directory. Never share storage,
   reuse the existing anonymous volume, delete volumes, or claim that existing
   single-broker messages have been migrated. Reserve separate localhost-bound
   probe ports (proposed JMS 62616/62617, console 8261/8262; verify availability).
   Rollback is selecting the original deployment with its original storage;
   it does not move messages produced into the HA pair back to the old broker.
4. **Discovery/reachability:** recommend container-network clients for this
   increment, including a real Java 11 RobotLink probe container. Advertise
   `artemis:61616` and `artemis-backup:61616`; bootstrap with
   `(tcp://artemis:61616,tcp://artemis-backup:61616)?ha=true&reconnectAttempts=-1`.
   Preserve simulator callTimeout=2000 where applicable. Static seed URLs do not
   fix inaccessible topology addresses. Published localhost ports are diagnostic
   access, not a host-client failover guarantee. If host/ROS clients must support
   HA now, approve a dual-reachable advertised-address plan before implementing;
   do not write host DNS/hosts files or advertise localhost to containers.
5. **Readiness/failback:** start primary, then backup; use authenticated broker
   operations for active-node readiness and backup-specific synchronization
   evidence. A passive backup's closed JMS acceptor is expected, so the existing
   TCP-only health check is unsuitable for it. Gate HA-ready on an active primary
   plus completed replica sync, with bounded waits and failure diagnostics; keep
   the 30000ms initial replication sync timeout initially. Set primary
   check-for-active-server=true and backup allow-failback=false. No automatic
   failback; operator identifies authoritative data and resynchronizes before
   a later controlled role change. A restart check is not network fencing.
6. **Client scope:** enable ha=true/reconnectAttempts=-1 in owned dispatch/simulator
   defaults and opt-in Compose client configuration. Recommend applying the HA
   environment URL to order/custody too through that optional Compose configuration,
   with no teammate application-source edits or live rollout; owner integration
   confirmation remains separate. Keep RobotLink factory ownership/API and Java 11
   dependency versions; update its example instructions and test the supplied URL.
   Retain finite initialConnectAttempts=0 (the client default), so a cold-start
   failure is visible; unlimited reconnect applies after connection. Approve a
   different cold-start policy explicitly if required. Keep bounded negative-test
   URLs rather than making authentication/outage tests retry forever.
7. **Validation boundary:** after approval, exercise only disposable infrastructure:
   actual broker startup/XSD validation; active/passive state and synchronization;
   authenticated clients and wrong-password rejection; unchanged queue policies,
   filters and Avro headers; persistent transaction/rollback, duplicate suppression,
   scheduled deadline and retry/DLQ checks. Verify retained data through controlled
   restart of the isolated pair without a live mission, recording the authoritative
   node/start order. Run Compose validation, standalone Java 11 HA URL/round trip,
   full Java 25 root Maven verify (including required native checks) and whitespace
   checks. Do not kill a primary during a mission or claim client/mission failover:
   that is C019. Finish with C018 evidence and independent-review handoff, no Git
   publication or live service rollout.

### Expected edit surface after approval

`deploy/artemis/` (HA configuration/startup/role-aware health checks/docs),
`deploy/compose/` (optional HA deployment/client settings), dispatch/simulator
application YAML and infrastructure tests, standalone RobotLink documentation/
compatibility tests, this document and C018's Week 2/progress/handoff evidence.
No contract, commons, strategy, native binding, mission logic or teammate source
change. Keep Week 1 and Week 2 trackers separate; preserve every other feature.

### Version-specific references and verification limits

Official tagged 2.44.0 sources read during preflight:

- [HA policy and synchronization](https://github.com/apache/activemq-artemis/blob/2.44.0/docs/user-manual/ha.adoc)
- [Network isolation and quorum](https://github.com/apache/activemq-artemis/blob/2.44.0/docs/user-manual/network-isolation.adoc)
- [Client reconnection/failover](https://github.com/apache/activemq-artemis/blob/2.44.0/docs/user-manual/client-failover.adoc)
- [Static cluster connectors](https://github.com/apache/activemq-artemis/blob/2.44.0/docs/user-manual/clusters.adoc)
- [Broker XSD](https://github.com/apache/activemq-artemis/blob/2.44.0/artemis-server/src/main/resources/schema/artemis-configuration.xsd)

The tagged XSD confirms primary check-for-active-server, replication voting/quorum
fields and backup allow-failback. This establishes configuration compatibility,
not runtime success. No broker pair, Compose HA configuration, Maven tests or Java
11 probes have been run. Prior feature test totals are not C018 evidence. Initial
sandbox DNS/socket failures were resolved by approved read-only external access.

The historical preflight stopped for approval of decisions 1–7. That approval
was subsequently given; the implementation above is verified and awaits
independent review. C018 remains in_progress until review acceptance.
