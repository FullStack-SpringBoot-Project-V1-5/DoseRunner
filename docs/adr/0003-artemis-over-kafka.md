# ADR 0003 — Apache Artemis rather than Kafka for DoseRunner messaging

- **Status:** accepted (decision owner: Gueddes; written by Chbel, as planned for week 3).
- **Date:** 2026-12-18
- **Scope:** every asynchronous exchange: domain events on `doserunner.events`, robot commands on
  `robot.commands`, telemetry on `robot.telemetry`, the dead-letter and expiry addresses.

## Context
DoseRunner moves medication between a pharmacy and hospital wards. The messages are few (one order produces about
ten events) and each one matters: a lost `RobotAssigned` leaves a nurse waiting, a duplicated `MissionCommand` sends
two robots. What the system needs from its broker:

1. **A timer per order.** `DispatchTimedOut` must arrive 120 s after an order is validated (C014), and again
   120 s after each breakdown (C021).
2. **Per-message failure handling.** A message that cannot be processed is retried a few times, then put aside
   with its error, without blocking the messages behind it.
3. **Duplicate suppression** for producers that retry after a crash (outbox relays).
4. **Selective subscriptions.** Dispatch only wants `OrderValidated` and `DispatchDecision`, not every event.
5. **Transactions with the database** of each service, through Spring's JMS support.
6. **Failover** without losing a command, on student laptops and later in kind (week 3: a single persistent
   broker is enough at our scale; the live/backup pair was removed to keep the stack small).

## Decision
Use **Apache Artemis 2.44** with the JMS 2.0 API (`spring-boot-starter-artemis`), one broker configuration
(`deploy/artemis/broker.xml`) shared by Compose, the integration tests and the cluster. Each need above maps to a
built-in broker feature:

| Need | Artemis feature used | Where |
|---|---|---|
| 1. timer per order | scheduled delivery (JMS 2.0 delivery delay) | order-service `DispatchTimeoutPublisher`, from `dispatch_timeout_outbox` |
| 2. failure handling | `max-delivery-attempts` 3, redelivery delay 1 s ×2 (max 10 s), then `DLQ` | `broker.xml` address settings |
| 3. duplicates | duplicate detection on `_AMQ_DUPL_ID` (`order:dispatch-decision:<eventId>`, `robot-sim:mission-aborted:<id>`, …) | outbox relays of order, dispatch, robot-sim |
| 4. selective subscriptions | multicast address with one queue per service and a JMS selector filter | `doserunner.events` → `dispatch-service` queue filter |
| 5. DB transactions | transacted JMS sessions: the message is acknowledged only after the database commit; a failure rolls back and redelivers | every `@JmsListener` |
| 6. failover | dropped in week 3: one broker, persistent journal, clients on `reconnectAttempts=-1`. A lost broker delays messages but loses none that were committed | `broker.xml` |

## Alternatives considered
**Apache Kafka.** It is the reference for high-throughput streams, durable logs and replay. Here it would cost more
than it gives:

- **No delayed delivery.** A 120 s timeout needs a scheduler of our own (a table polled by each service, or a
  delay-topic chain). Artemis does it per message.
- **No per-message DLQ.** A consumer commits offsets per partition; one poison message blocks its partition unless
  we build retry and dead-letter topics ourselves (Spring Kafka can, but it is application code and more topics).
- **Selectors.** Kafka consumers read the whole topic and filter in code, or we split topics per event type,
  which multiplies topics and the ordering questions between them.
- **Duplicates.** Kafka's idempotent producer only covers retries inside one producer session. Our relays restart
  after a crash, which needs our own deduplication anyway; Artemis keeps an ID cache per address.
- **Footprint.** A Kafka cluster with KRaft and replication factor 3 is heavier than one Artemis broker on a laptop
  that also runs Postgres, five services, Istio and a ROS container.
- **Volume.** One order is about ten events; telemetry is one small message per robot per tick (19 bytes in
  Avro). Kafka's throughput is not needed.

**RabbitMQ.** It has DLX dead-lettering, routing with filters and a delayed-message plugin. It was not chosen
because the course targets the JMS API and Artemis is the Jakarta reference broker with Spring Boot support; the
delayed delivery is a plugin in RabbitMQ and built in in Artemis.

## Consequences
- **Good:** timeouts, retries, DLQ, deduplication and filtering live in the broker configuration, not in every
  service. A service gets the guarantees by using the shared `broker.xml`, as the Testcontainers tests do.
- **Accepted:** no replay of the history. A new consumer only sees messages sent after its queue exists, so queues
  are declared in `broker.xml` before their consumers ship. Audit history lives in the databases
  (`processed_event`, the custody chain), not in the broker.
- **Accepted:** delivery is at least once. Every consumer keeps an inbox (`processed_event`) and compares payload
  fingerprints, so a redelivery changes nothing.
- **Accepted:** the scheduled timeout can arrive late when the broker is down; order-service treats the first
  committed decision as the winner (ADR 0002), not the timestamps.
- **To watch in the mesh:** the Artemis core protocol is raw TCP; the Service port is named `tcp-core` with
  `appProtocol: tcp` so Istio does not parse it as HTTP, and port 61616 is restricted by AuthorizationPolicy.
