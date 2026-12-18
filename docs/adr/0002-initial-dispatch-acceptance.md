# ADR 0002 — Initial dispatch requires durable order-service acceptance

- Date: 2026-12-03.
- Status: direction approved by Wassim; Chbel agreement reported by Wassim.
  Shared-contract review and joint integration acceptance remain outstanding.
- Scope: initial dispatch only; no C020/C021 cancellation or reassignment.

Order-service owns the order/stock transaction and decides whether initial
assignment or timeout wins. Dispatch selection is a reservation, not physical
authorization. Only a matching durable ACCEPTED decision permits MissionCommand
publication. A timeout winner is persisted even before a dispatch candidate exists.

Use one DispatchDecision event on the existing event address. Split assignment
and command publication into independently recoverable immutable outbox phases.
The already-published assignment must not be resent in a transaction containing
the first command: Artemis duplicate rejection could roll both back.

Persist inbox identity/fingerprints and decisions. Negative outcomes prevent
late validation from resurrecting initial dispatch. Suppression and safe release
are atomic in the dispatch DB; stock compensation and decision publication intent
are atomic in the order DB. DB/JMS commits remain separate and physical execution
is not exactly once across arbitrary robot restarts.

The first eligible order transaction that commits wins; delayed scheduled trigger
delivery does not introduce a separate timestamp-based assignment veto. Retain
C014's original stable timeout identity, deadline and durable producer relay.

Legacy queued/executing commands and ambiguous outbox markers need operator
reconciliation. Never mix old ungated publishers with the new flow. C019's
adapted fixture needs new manual proof; existing evidence remains historical.

Exact protocol, owner paths and acceptance matrix:
[C014_C005_ASSIGNMENT_ACCEPTANCE_PROTOCOL.md](../C014_C005_ASSIGNMENT_ACCEPTANCE_PROTOCOL.md).
