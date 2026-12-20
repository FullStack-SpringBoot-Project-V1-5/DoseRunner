# Chbel Week 2 follow-up — 2026-12-04

## Scope and pinned evidence

Our acceptance gate is 825dc94c4520f8043204c3c58fb5260506099471. Chbel PR17 remains 7c5feef10342e097f6d7118c52372ff4da51bbb8 and includes that ancestor. Joint evidence: /tmp/week2-joint/REPORT.md. This follow-up does not enable C020/C021, replacement missions or a new cancellation contract.

## C019 — Manual Artemis failover and mission continuity verification

The fixture in our published 825dc94 is already adapted: stage immutable bytes, relay the offer, assert another relay cannot send the WAITING command, persist an explicitly synthetic acceptance through the existing store and transaction boundary, then exercise separate command publication. A call to store.stage alone does not mean it retains the old paired-publication flow. The previous adapted manual run passed; a fresh follow-up manual run is recorded separately under /tmp/week2-joint/c019-followup. Neither synthetic HA fixture is presented as a real order-saga-under-HA proof.

## C005 — OrderValidated listener and command/event publication

Retries read the stored assignment bytes and preserve the original eventId/occurredAt/path/ETA. The publisher decodes and deterministically encodes the same Avro record; the new regression asserts each BytesMessage.writeBytes equals the original stored byte array on the failed send and successful retry. Both publish eventType=RobotAssigned and the matching canonical orderId, plus traceId and stable per-kind duplicate ID. No retry generates a fresh eventId or timestamp. No publisher behavior change is needed.

## Proposed policy: unrelated OTHER_ASSIGNMENT_ACCEPTED rejection

Proposal for owner agreement before C020/C021, not implemented:

- Validate Avro/body/header identities and the existing inbox fingerprint first. An event UUID reused with changed payload remains a conflict.
- Preserve strict binding and authoritative-outcome conflict detection for the locally bound candidate. A rejection for our accepted candidate must never release its robot or revoke its command.
- A future safe durable no-op may be allowed only for REJECTED / OTHER_ASSIGNMENT_ACCEPTED on a known order with an already persisted local ACCEPTED winner, when both mission and cause are demonstrably different from that bound winner. Record the receipt/audit identity without changing winner, outbox, robot, hold or sequence.
- A changed cause alone does not prove an unrelated candidate. Same mission with a different cause/robot, missing local winner, ambiguous history or contradictory bound outcomes retain fail-closed handling and investigation.
- An arbitrary unknown candidate must not be acknowledged solely because its reason string says OTHER_ASSIGNMENT_ACCEPTED. If later multiple attempts/reservations are supported, reconcile/release their own resources under a separately agreed replacement-attempt protocol.

Current one-initial-candidate architecture cannot legitimately create that second local candidate. Keep current rejection behavior until this narrow no-op is agreed and tested. No replacement is started after MissionAborted: the order-side initial winner remains fixed, a new candidate is rejected and timeout may move VALIDATED to MANUAL_DELIVERY without another initial-decision reply.

## C018 — Artemis replicated primary/backup HA configuration

The override intentionally places postgres and all applications in profile applications. Plain full up therefore starts the two brokers only; waiting longer does not enable the applications. Full startup requires --profile applications. Explicitly naming selected services activates their profiles, explaining why Chbel's smaller command starts them.

Reproduction/evidence: /tmp/week2-joint/ha-startup. Existing image IDs were pinned and tested JARs mounted read-only; development tags were not rebuilt. On this machine the full profile also exposes a stale custody runtime missing libsodium.so.23. The checked-in Dockerfile.native already installs libsodium23, so that cached-image failure does not justify changing another owner's service or silently changing C018 dependencies. A separate test image is used to verify the diagnosis.

For the real team stack, use a fresh isolated project and build the current native image under a separate tag before full-profile startup. Do not run that command over an unresolved failed-over pair or reuse old primary volumes.

## Review and release boundary

Independent PR17 review is read-only and local; no GitHub approval/comment is submitted. Shared-contract approvals from all owners, predecessor merges #16/#18 and checks against resulting develop remain required. The follow-up initially preserved statuses; the final acceptance reconciliation below supersedes that status snapshot. Logs, counts, preservation and the final review are linked by the follow-up report under /tmp/week2-joint.

## Final executed verification

Combined PR17 7c5feef plus the local retry test: focused DispatchEventPublisherTest 2/2 passed; full Java25 Maven verify 644 tests =470 Surefire+174 Failsafe across87 XML suites/all12 reactor entries successful, zero failures/errors, one conditional schema-baseline skip. Explicit-baseline gate rerun is logged separately. Logs: /tmp/week2-joint/chbel-retry-focused.log, chbel-followup-full.log, chbel-followup-counts.json and chbel-followup-schema-gate.log.

Fresh adapted manual C019 follow-up PASSED: activation0.721767s, telemetry resume62.369136s, pending command preservation, original robot process, positive replay acknowledgments and seq2 destination/battery checks. See /tmp/week2-joint/c019-followup/result.json. All five new HA fixtures stopped, lock retained until final inspection, stale primary restart=no. This is independent of Chbel's reported HA acceptance run.

Full HA application profile: all8 services healthy after correcting only the disposable cached custody runtime and its new key-volume ownership. Original native Dockerfile already installs libsodium and creates /app/secrets for app. No application/HA production configuration fix required. Default profile selection and stale-image/key-volume diagnostics are separate. Final snapshots: /tmp/week2-joint/ha-startup/final-running-inspect.json and stopped-inspect.json. Existing images and keys were not rebuilt or modified.

Independent local PR17 review: PASS, zero demonstrated actionable defects for initial dispatch. /tmp/week2-joint/pr17-independent-review.md. No GitHub approval/comment posted. Technical integration ready; merge still requires team contract reviews, predecessor #16/#18 merges and final checks on resulting develop. This report does not approve release or enable replacement missions.

Explicit develop schema-baseline rerun: 6/6 passed, zero skips. Final preservation audit passes all checks: original67 containers/33volumes/images/config/mounts/restart policies retained; initially stable lifecycle identities unchanged. All24 test containers created across the joint and follow-up sessions are stopped;16 new volumes retained for evidence. The original dispatch's pre-existing automatic restart loop remains untouched. Audit: /tmp/week2-joint/chbel-followup-preservation.json. Authored scope is one dispatch retry test, this document, relevant evidence in the two trackers, progress and handoff. Initial follow-up statuses were unchanged; final reconciliation follows.

## Final acceptance reconciliation — 2026-12-04

C014 and C015 are **passed for their documented acceptance criteria on the combined revision**, not release-approved or evidence that either branch independently contains both services. PR17 at `7c5feef10342e097f6d7118c52372ff4da51bbb8` contains our `825dc94c4520f8043204c3c58fb5260506099471`; both remote heads and develop `548f459b62af39f0664354fe2ee7b0136f98a6bd` were rechecked during finalization. The only extra tested Java change is the local retry regression. Historical tracker evidence describes its original snapshots; the latest evidence and notes supersede earlier pending-integration statements.

### C014 — Scheduled DispatchTimedOut and logical cancellation

| Acceptance criterion | Result and evidence |
| --- | --- |
| Valid validation durably schedules a timeout even without an assignable robot | PASS. `DispatchTimeoutIT.validationSchedulesPersistentAvroWithoutWaitingForAnyRobotOrSaga` persists the intent independently of dispatch; failed/no-capacity assignment cannot roll it back. Dispatch no-capacity/rollback regressions also pass. |
| No delivery before deadline; production delay 120 seconds | PASS. Real Artemis test uses a three-second override, verifies no early receive and persistent delivery after the deadline. `DispatchTimeoutIntentFacadeTest` asserts the production default. The long-delay joint probe injects stored bytes to control arbitration; it is not evidence of early scheduled delivery. |
| Prompt RobotAssigned; MissionCommand only after durable acceptance, independent of timeout delay | PASS. Joint probe independently advances assignment/decision relays, observes WAITING with no command while decisions are delayed, then READY and actual simulator movement. No timeout wait is needed for acceptance. |
| Replay has no additional business effect; timeout recoverable under agreed failure policy | PASS. `DispatchTimeoutIT` 8/8, `DispatchArbitrationIT` 10/10 and dispatch integration tests cover stable identity, stock release once, concurrent winners, rollback, publication failure, lost sent markers and worker recovery. Joint injected marker failure preserves pending decision bytes and retries safely. |
| Chbel handles an unassigned timeout and ignores timeout after progress | PASS. His reported Compose results are supporting evidence. Independently executed combined services and his real database/broker arbitration tests prove MANUAL_DELIVERY with stock release once, targeted late rejection, and an unchanged accepted/progressed order on later timeout. |

### C015 — Avro gRPC FleetService server and I4 integration

| Acceptance criterion | Result and evidence |
| --- | --- |
| Shared schemas/descriptors interoperate with Chbel client over gRPC | PASS. Production `OrderTrackingFacade` / `FleetEtaClient` obtains DISPATCH_ESTIMATE from the actual dispatch server over TCP. Compose binding is `DISPATCH_GRPC_ADDRESS=0.0.0.0`, order host `DOSERUNNER_ORDER_FLEET_HOST=dispatch-service`, port 9090. |
| GetEta read-only with agreed routing; ReserveRobot retry/concurrency idempotency | PASS. `FleetGrpcIT` 16/16 and `LoadAwareFleetGrpcIT` 19/19 verify route ETA, no ETA writes, immutable reservation replies/expiry, competing requests and recovered contexts. |
| RPC reservation and event assignment cannot duplicate active missions/double-book | PASS. Real PostgreSQL reservation/assignment concurrency tests assert a single mission/outbox and the same held robot; competing orders cannot obtain the same reservation. |
| Agreed invalid/unavailable behavior and real I4 | PASS. Real transport tests cover INVALID_ARGUMENT, FAILED_PRECONDITION and unavailable results. Joint exclusive table lock deterministically blocks actual ETA RPCs to verify deadline, fallback and OPEN circuit; `FleetEtaClientTest` 7/7 covers client recovery behavior. |

### Evidence accounting and limits

- Latest full Java 25 verification: **644 reported tests, 643 executed, one conditional baseline skip**, zero failures/errors, 470 Surefire + 174 Failsafe, 87 XML suites and all 12 reactor entries successful. The separate explicit baseline run executes all six schema-gate tests with zero skips. These counts overlap; do not add them as unique tests or call the full run skip-free. The earlier 643-reported reactor run predates the added retry regression.
- The publisher retry regression passes 2/2 and verifies identical serialized bytes on both failed publication and retry, including eventId/occurredAt and eventType/orderId/trace/duplicate headers. No publisher production change was needed.
- Earlier standalone Java 11 verification on the same combined production revision: 26 tests (7 unit + 19 integration/runtime), including actual Java 11 and explicit writer-schema v1/v2 decoding. It was not rerun for the test/docs-only follow-up. Production telemetry remains v1; mixed-version discovery and v2 promotion are excluded.
- Fresh C019 manual run: backup activation 0.721767 seconds, telemetry recovery 62.369136 seconds, original simulator process and stable command bytes preserved, replay acknowledgments and subsequent mission sequence verified. The HA fixture uses explicitly synthetic durable acceptance; real saga acceptance is established separately by the joint probe. C019 remains passed. Manual failback, partitions/fencing and ROS failover are unverified.
- C018 remains passed. Default HA Compose starts only brokers by design; `--profile applications` selects the full stack. All eight isolated services reached healthy after correcting the disposable cached custody image/native library and newly created test key-volume ownership. This diagnoses the local fixture, not Chbel's exact machine. No original image tag, key volume or production configuration changed.
- Independent local PR17 review found no demonstrated actionable initial-dispatch defect. It is not a submitted GitHub approval. Required all-owner contract/SPI review, current CI, #16/#18 predecessor merges and revalidation of updated #17 against resulting develop remain merge gates. **NOT READY TO MERGE until those gates are met.**
- Initial dispatch only: after abort, do not start a replacement. The initial winner remains fixed; another candidate is rejected, and timeout can move VALIDATED to MANUAL_DELIVERY without a new initial-decision reply. C020/C021 remain pending and unauthorized.
- Unrelated `REJECTED / OTHER_ASSIGNMENT_ACCEPTED` handling above remains a proposal. Current consumer may DLQ that unrelated candidate; bound-candidate conflicts must still fail closed. No policy change is implied by marking initial-dispatch acceptance passed.
- Quiescent rollout still requires operator reconciliation of legacy/ambiguous outboxes and already queued/executing commands, coordinated catalogs and durable queue filters. Acceptance gating does not physically cancel published commands. Separate database/JMS commits, finite broker duplicate caches and volatile simulator history prevent an exactly-once claim.

Finalization reviewed the existing test diff, pinned heads, source assertions, count manifest, gate log, manual result and preservation audit. It changed documentation/tracker records only and did not rerun runtime suites or refresh hosted CI. Publication drafts are prepared locally; no staging, commit, push, PR update, approval or merge was performed. Local trackers/progress/handoff remain outside the established publication allowlist.
