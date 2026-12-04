# Week 1 journal: Chbel (order-service, contracts · niche: Apache Avro)

## Done
| Day | What | Where |
|---|---|---|
| 1–2 | v0.1 contracts session with the team: event and gRPC schemas (`.avsc`), shared `common/` types, tag `v0.1-contracts` | `contracts/src/main/avro` |
| 2–3 | `AvroMessageCodec` (single-object encoding, fingerprint → writer schema through a `SchemaStore`), JMS adapter `AvroJmsMessages` (BytesMessage + `eventType` / `orderId` / `traceId` properties) | `contracts/.../messaging` |
| 3 | `AvroMarshaller` and the `FleetService` gRPC descriptors (`GetEta`, `ReserveRobot`), so gRPC also speaks Avro | `contracts/.../grpc` |
| 3–4 | order-service model: order, stock (available / reserved), formulary, wards, Flyway schema + seed, business objects | `order-service/bo`, `dao` |
| 4 | Transactional place / validate / reject, cached formulary, REST API with `ApiError` | `order-service/facade`, `pres` |
| 5 | `OrderPlaced` and `OrderValidated` published as Avro **after commit** on `doserunner.events` | `order-service/messaging` |
| 5 | Thymeleaf pages: nurse new order, pharmacist validation queue, order detail | `order-service/pres/ui` |
| 6 | ArchUnit pyramid rules, Testcontainers Postgres + Artemis integration tests | `order-service/src/test` |
| 6–7 | **I2** (identity JWT in order-service, rate limiting) and **I3** (`OrderValidated` read by dispatch) proven by tests on the real `broker.xml` and in compose | PR #16 |
| 7 | `docs/NicheIntegration-avro.md` | `docs/` |

## What I learned
- Avro single-object encoding puts the schema fingerprint in the first 10 bytes, so a consumer knows exactly which
  writer schema produced the message and resolves it against its own reader schema.
- `SchemaCompatibility` from the Avro library is enough to check backward compatibility; no registry server is needed
  at our size.
- Publishing in `afterCommit` keeps a rolled-back order from being announced. The price is a small window where a
  crash right after the commit loses the event (an outbox closes it).
- Testcontainers with the real `deploy/artemis/broker.xml` catches what an embedded broker hides (the filter on the
  `dispatch-service` queue, redelivery settings).

## Problems and how they were solved
- Avro `timestamp-millis`: `Instant.now()` carries nanoseconds, so events did not round-trip in equality tests.
  Truncating to millis in the mapper fixed it.
- The dispatch queue on the real broker filters on `eventType = 'OrderValidated'`, so the I3 test reads the FQQN
  `doserunner.events::dispatch-service` instead of the address.
- The week 1 gate script fails its log checks on a path with a space (unquoted `$HERE`). Reported to deploy; the flow
  itself passes.

## Open / next week
- Saga in order-service: consume `RobotAssigned`, `PickupConfirmed`, `DeliveryConfirmed`, `MissionAborted`,
  `DispatchTimedOut` with an idempotence table, and the compensation on timeout.
- Missing REST endpoints from the retro: `POST /orders/{id}/delivery`, `POST /pharmacy/orders/{id}/pickup`.
- I4: `GetEta` over gRPC behind a circuit breaker with a fallback.
- `RobotTelemetry` v2 evolution tests and the `avro-compat` CI job.
- Retro point "keep Avro, no fallback to Protobuf": confirmed.
