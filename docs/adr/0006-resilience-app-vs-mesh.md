# ADR 0006: Resilience in the application and in the mesh, without multiplying retries

- **Status:** accepted (decision owner: Mouheb; written by Chouket, as planned for week 3).
- **Date:** 2026-12-20
- **Scope:** the synchronous call order-service → dispatch-service `FleetService.GetEta` (gRPC 9090), and the
  gateway routes in front of the HTTP APIs.

## Context
Two layers can retry the same call:

- **Resilience4j** in order-service (`FleetClientConfig`): retry, circuit breaker and the "ETA unknown" fallback.
- **Istio/Envoy** sidecars (`deploy/istio/doserunner/traffic.yaml`): retries, timeouts, outlier detection.

Retries stack. With 3 attempts in each layer, one failing ETA lookup becomes **3 × 3 = 9** calls to dispatch, at the
moment dispatch is already struggling. Each layer looks reasonable alone; together they amplify an outage.

## Decision
Each concern lives in **one** layer, and the retry budget across both layers is capped.

| Concern | Layer | Why there |
|---|---|---|
| Circuit breaker + fallback | app (Resilience4j) | only the app knows what to show instead ("ETA unknown"), and the breaker state is exported to Prometheus |
| Deadline per attempt | app (gRPC deadline 1 s) | travels with the call as `grpc-timeout`, so every hop sees the same budget |
| Retry of a failed attempt | app: 2 attempts, 200 ms apart, only on `UNAVAILABLE`, `DEADLINE_EXCEEDED`, `RESOURCE_EXHAUSTED` | the app retries what it understands |
| Retry of a connection that failed | mesh: 1 retry, 450 ms per try, only on `unavailable,connect-failure,refused-stream,reset` | Envoy sees a dead pod or a reset before the app does and can pick another pod |
| Ejecting a failing pod | mesh (outlier detection: 3 × 5xx → 30 s out) | needs the view across pods that only Envoy has |
| Edge timeouts, rate limit | mesh (gateway: 10 s, 120 req / 10 s) | protects every service the same way, before a JVM sees the load |

**The cap.** At most 2 app attempts × 2 Envoy tries = **4** calls to dispatch per ETA lookup, instead of 9. Envoy's
route timeout (1 s) equals the app's deadline, so Envoy's two tries fit inside one app attempt and never extend it.
The worst case for the user is about 2 × 1 s + 200 ms before the fallback. After 4 calls in the sliding window of 10,
a 50 % failure rate opens the breaker; then neither layer calls dispatch for 10 s.

**Why not `retryOn: 5xx`.** gRPC returns errors as HTTP 200 with a `grpc-status` trailer, so `5xx` hardly ever
matches a gRPC failure; the gRPC conditions (`unavailable`, `reset`) are the ones that work. On the HTTP gateway
routes, retrying a 5xx could repeat a `POST /orders` that the service had already committed, so the gateway retries
only `connect-failure,refused-stream,unavailable`, where the request never reached the application.

## Alternatives considered
- **Everything in the mesh.** No library in the app, but Envoy cannot return a domain fallback; the nurse would get
  an error page instead of an order with "ETA unknown".
- **Everything in the app.** Works without Istio (Compose, tests), but the app cannot see which pod is failing, and
  every service would have to configure edge limits itself.
- **Retries in both layers with defaults** (Istio's default is 2 retries on `connect-failure,refused-stream,unavailable,cancelled,retriable-status-codes`).
  This is the multiplication above; we set every value explicitly instead.

## Consequences
- **Good:** an outage of dispatch costs at most 4 calls per lookup, then none while the breaker is open.
- **Good:** the demo shows both layers: `demo/fault-dispatch.yaml` delays half the calls by 5 s, the 1 s deadline fails
  them, the breaker opens and the fallback appears.
- **Accepted:** the values are in two files (`order-service/application.yml` and `traffic.yaml`); a change to one must
  be checked against the cap here.
- **Accepted:** in Compose, without Envoy, only the app layer exists. The behaviour is the same apart from the pod
  ejection.
