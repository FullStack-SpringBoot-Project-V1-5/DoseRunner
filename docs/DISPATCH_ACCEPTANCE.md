# Initial dispatch acceptance gate

2026-12-03, artemis/week2 on baseline 13245cc. Implementation authorized by
Wassim after he reported Chbel's agreement. No C020/C021 work or new cancellation
contract. [Protocol](C014_C005_ASSIGNMENT_ACCEPTANCE_PROTOCOL.md) and
[ADR](adr/0002-initial-dispatch-acceptance.md) record the agreed direction.

## Runtime behavior

OrderValidated processing atomically reserves a BUSY robot, creates the local
ASSIGNED mission, records validation/inbox identity and stages immutable
RobotAssigned/MissionCommand bytes with a stable per-robot sequence. WAITING is
outbox state, not a new robot or mission status.

The relay publishes only RobotAssigned initially. The command waits indefinitely
for a valid durable DispatchDecision from order-service; no local timeout guesses
acceptance. Each relay call sends one eligible phase. WAITING work cannot block
other READY commands or unsent offers. Original payloads, trace, robot selector,
JMSXGroupID and per-kind duplicate IDs survive retries.

DispatchDecisionListener decodes the new contract and checks order headers before
delegating to the transactional facade. The facade validates UUIDs, outcome,
reason/null combinations, candidate/cause/robot binding and inbox payload hashes.
Only a matching ACCEPTED outcome makes the command READY. Database check and
composite foreign-key constraints require an ACCEPTED decision binding for READY;
the relay independently verifies that binding before selecting a command.

TIMED_OUT persists an order tombstone even before validation/assignment arrives.
It or a targeted REJECTED reply suppresses the unaccepted command, marks its
mission ABORTED and releases only its reservation under the existing fleet locks.
Another active assignment or independently OFFLINE robot is not made IDLE.
Unused C015 holds expire; consumed holds stay consumed. New reservation and
validation requests cannot revive the rejected initial dispatch. Sequences are
not recycled after suppression. A new event UUID cannot change the initial
validation's semantic fields.

Repeated identical outcomes are idempotent. A targeted DISPATCH_TIMEOUT rejection
and the order-wide timeout notification may arrive in either order. Other
contradictory outcomes preserve the first decision and fail through existing
redelivery/DLQ handling, without freeing an accepted robot. The raw scheduled
DispatchTimedOut is never consumed as an authoritative rejection by dispatch.

## Integration prerequisites

The agreed DispatchDecision schema/catalog is added locally because Chbel's
inspected remote branch e1be567 had not yet added it. Chbel owns the atomic saga
decision/outbox producer; no order-service implementation is modified here.
Confirm identical schema fields/order/fingerprint when combining the branches,
and obtain the normal shared-contract reviews. This is not joint saga acceptance.

Deploy all consumers that decode the unfiltered event address with the new
ContractCatalog before emitting decisions. An old single-object codec cannot
discover this new fingerprint merely because its listener ignores unknown events.
Dispatch's durable queue filter now includes OrderValidated and DispatchDecision;
its two listeners use disjoint selectors. Broker startup uses that filter for
both default and HA deployments, without changing replication policy.

Do not run this new dispatch publisher against Chbel's old saga and expect robot
motion: without durable decision replies commands correctly remain WAITING.
Production telemetry remains v1. RobotLink needs no new event schema; Java 11
handoff behavior remains unchanged.

## Migration and rollout

Dispatch V4 adds outcome/validation storage and gated outbox metadata. Every
pre-existing outbox row is LEGACY_RECONCILE, retaining bytes and original sent
markers. Neither a pending marker nor a legacy sent pair proves durable order
acceptance. The relay excludes all legacy rows; decision processing refuses to
release a legacy mission automatically. The new gate does not cancel a command
that was already queued or executing.

At an agreed quiescent boundary, stop old publishers/new validations, inventory
and reconcile outstanding orders/missions/commands with operators, then apply
the migration and deploy matching consumers/decision producer/gated dispatch.
Do not mix old ungated publishers with this flow or purge queues to resolve it.
Editing broker.xml alone does not update an already-deployed queue's filter;
coordinate an in-place operator change and inspect the live binding. No existing
development broker, database, queue or persistent volume was modified here.

Database and broker commits remain separate. Each phase retries stable bytes/IDs
after uncertain sends; the bounded Artemis duplicate cache is supplementary to
durable business deduplication. Exactly-once hardware execution across arbitrary
robot restart is not guaranteed. Replacement-attempt identity, abort/revocation
and reassignment remain C020/C021 work.

## Verification boundary

Real PostgreSQL/Artemis dispatch tests cover both strategy implementations,
decision delivery, no command before acceptance, timeout-before-validation,
late/replayed/conflicting events, concurrent timeout/validation, stock-independent
reservation release, rollback, restart, both phase marker-loss windows, and
legacy migration preservation. The order-side stock/decision transaction must be
proved jointly after Chbel's implementation is available.

C019's synthetic outbox fixture stages an explicit durable acceptance after
proving the WAITING gate. Its byte/sequence/recovery assertions are retained;
the existing historical manual failover run is not evidence for this changed
fixture. A new manual demonstration remains required. Test commands/counts and
limitations for this increment are recorded in progress.md and the trackers.

Final local verification on NixOS OpenJDK 25.0.4 / wrapper Maven 3.9.16:

- Focused 75 tests (28 Surefire + 47 Failsafe), zero failures/errors/skips.
  The final migration uniqueness/ambiguous-history guards were added afterward
  and are covered by the final clean reactor below.
- Full clean reactor 539 tests (393 Surefire + 146 Failsafe), 74 XML suites,
  all 12 reactor entries successful, zero failures/errors/skips; real libsodium
  required. Finished 2026-12-03T15:20:13+01:00 in 6m33s. Final Java/schema/migration/
  broker/probe hashes matched throughout this run.
- Standalone RobotLink 26 tests (7 unit + 19 integration), including real
  Temurin 11.0.33 ordinary/HA probes and both telemetry wire directions; no
  failures/errors/skips. C019 retained 38 Python and 7 compiled Java safety checks.

Commands ran through `rtk proxy` with `repowise distill`; isolated Testcontainers
required approved access outside the sandbox. Logs/counts/XML snapshots are in
`/tmp/acceptance-{focused,full,java11}*`; the initial focused attempt's missing
AvroTrust initialization in the new unit fixture was corrected before the passing
runs. Focused tests overlap the full reactor. No hosted CI result is claimed.

```sh
export JAVA_HOME=/run/current-system/sw/lib/openjdk
export MAVEN_USER_HOME=/tmp/doserunner-maven
rtk proxy repowise distill ./mvnw -B -ntp \
  -Dmaven.repo.local=/tmp/doserunner-maven/repository -pl dispatch-service -am \
  -Dtest=DispatchDecisionContractTest,AvroMessageCodecTest,DispatchDecisionListenerTest,DispatchEventPublisherTest,OrderValidatedListenerTest,FleetPersistenceTest \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dit.test=DispatchMessagingIT,LoadAwareMessagingIT,DispatchAcceptanceMigrationIT \
  -Dfailsafe.failIfNoSpecifiedTests=false verify
export JAVA_TOOL_OPTIONS=-Ddoserunner.sodium.lib=/nix/store/gaaqqkh7pvr85vh2vdclw8z2m4w1lq8q-libsodium-1.0.20/lib/libsodium.so
rtk proxy repowise distill ./mvnw -B -ntp \
  -Dmaven.repo.local=/tmp/doserunner-maven/repository clean verify
rtk proxy repowise distill ./mvnw -B -ntp \
  -Dmaven.repo.local=/tmp/doserunner-maven/repository \
  -f robot-sim/robot-link/pom.xml verify
```

Exact DispatchDecision CRC-64-AVRO `c8299b441b70ea97` and schema shared with
[Chbel on PR #17](https://github.com/FullStack-SpringBoot-Project-V1-5/DoseRunner/pull/17#issuecomment-7381194270).
Normal shared-contract review, joint saga/stock/motion proof and the adapted C019
manual demonstration remain outstanding; none is inferred from the passing build.
