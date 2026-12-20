# Niche integration: Istio service mesh (owner: Mouheb)

> Status: **week 2, done 2026-12-01.** The 5 DoseRunner services, Postgres and Artemis run in kind with sidecars,
> strict mTLS, JWT at the gateway and zero-trust policies (§8). Week 1 (Bookinfo try-out) is kept below for the report.

## 1. Why Istio (the problem it solves)
DoseRunner has 4 Spring services plus a robot simulator. Without a mesh, each service handles the network itself:
TLS between services, retries, timeouts, rate limits, and trace propagation.
Istio moves that work into an Envoy **sidecar** next to every pod, configured by `istiod`:

| Need in DoseRunner | Without a mesh (today, compose) | With Istio (week 3) |
|---|---|---|
| Encrypt service-to-service traffic | plain HTTP inside the compose network | automatic **mTLS** (`PeerAuthentication` STRICT), certificates rotated by istiod |
| "Only order-service may call dispatch gRPC" | nothing stops another container | `AuthorizationPolicy` on the caller's SPIFFE identity |
| Reject a bad JWT before it reaches the app | each service validates it (`commons/sec`) | `RequestAuthentication` at the gateway with identity's JWKS. The app check stays as defence in depth |
| One entry point, routes by prefix | 4 ports (8081–8084) | `Gateway` + `VirtualService`: `/auth`, `/admin` → identity · `/orders`, `/pharmacy`, `/formulary` → order · `/fleet` → dispatch · `/custody` → custody |
| Rate limit | `RateLimitFilter` in each JVM (Bucket4j, per user) | plus Envoy **local rate limit** on the gateway (per pod, before the JVM) |
| See who calls whom | logs + traceId | Kiali graph, Jaeger traces, Prometheus/Grafana metrics, with no code change |
| Retries / timeouts / circuit breaking | hand-written per client | `DestinationRule` (outlier detection) + `VirtualService` (retries, timeout) |

The application code doesn't change. The `traceparent` header already handled by `CorrelationIdFilter` is the
same W3C header Envoy propagates, so Jaeger spans and the `traceId` in our JSON logs will match.

## 2. What was built in week 1
| File | Purpose |
|---|---|
| `deploy/istio/kind-config.yaml` | kind cluster `doserunner` (1 control-plane node) |
| `deploy/istio/bookinfo-setup.sh` | cluster → `istioctl install --set profile=demo` → sidecar injection → Bookinfo → addons → checks |
| `deploy/istio/peer-authentication-strict.yaml` | mesh-wide strict mTLS (reused for DoseRunner in week 3) |

Versions: kind v0.33.0 (node image `kindest/node:v1.37.0`) · Istio 1.32.0 · kubectl 1.36 (bundled with Docker Desktop).
The first run of the script took about 5 minutes (node image + Istio + addon images pulled once).

## 3. How to try it
```bash
# tools: kind, istioctl on PATH; ISTIO_HOME = unzipped istio-1.32.0 (holds samples/)
ISTIO_HOME=~/tools/istio-1.32.0 sh deploy/istio/bookinfo-setup.sh

kubectl port-forward -n istio-system svc/istio-ingressgateway 8080:80
# http://localhost:8080/productpage
for i in $(seq 1 100); do curl -s -o /dev/null http://localhost:8080/productpage; done
istioctl dashboard kiali

kind delete cluster --name doserunner    # free the RAM afterwards
```
On kind the ingress gateway's `LoadBalancer` service stays `<pending>` (no cloud load balancer), so we use
`port-forward`.

## 4. What to observe (and what it proves)
1. **Sidecar injection:** `kubectl get pods` shows `2/2` per pod. The namespace label `istio-injection=enabled`
   makes istiod's mutating webhook add an `istio-proxy` container. A pod created before the label has `1/1` and
   is outside the mesh until restarted.
2. **Kiali graph:** productpage → details, productpage → reviews (v1/v2/v3) → ratings. The 3 `reviews` versions
   share the traffic round-robin. That's the basis for the week 3 canary of `dispatch-strategy-v2`.
3. **mTLS:** after `peer-authentication-strict.yaml`, Kiali shows a lock on every edge. A pod without a sidecar
   gets `connection reset` when it calls `productpage:9080` in plain text. That's the proof that STRICT is enforced.
   **Checked 2026-11-26:** through the gateway `/productpage` still answers 200 (sidecar to sidecar = mTLS), while a
   `curlimages/curl` pod with `sidecar.istio.io/inject=false` calling `http://productpage.default:9080/productpage`
   fails with curl exit 56 (connection reset by the receiving Envoy).
4. **Tracing:** Jaeger shows one trace for productpage → reviews → ratings. Envoy creates the spans. The app only
   forwards the headers.

## 5. Resource use (decides whose machine hosts the week 3 cluster)
| What | Measured |
|---|---|
| Host | 24 GB RAM, 16 threads, Docker VM limit 12 GB |
| kind node after Istio demo + Bookinfo + addons, idle (`docker stats`) | **2.4 GB**, CPU about 17 % |
| Same, after 150 requests + strict mTLS | **2.6 GB**, CPU about 18 % |
| Pods | 6 Bookinfo (2/2 each), istiod, 2 gateways, Kiali, Jaeger, Prometheus, Grafana, Loki |
| Plus 5 DoseRunner JVMs (about 300-400 MB each with sidecar) + Postgres + Artemis (week 3 estimate) | about 5-6 GB in total |

Measured, the mesh itself is far below the blueprint estimate of about 16 GB, so this machine can host the week 3
cluster. If memory gets tight, options are the `minimal`
profile (no egress gateway, lower trace sampling), dropping Grafana, and one replica per service.

## 6. Plan (items 1–5 done in week 2, see §8)
1. ~~Images → `kind load`~~ · 2. ~~`deploy/k8s/`~~ (Postgres and Artemis ended up **meshed**, not PERMISSIVE: see §8)
· 3. ~~Gateway + VirtualService~~ · 4. ~~RequestAuthentication + JWT policy~~ (UI pages are not routed by the gateway)
· 5. ~~gRPC policy, order-service only~~
6. Envoy local rate limit on the gateway (`EnvoyFilter`), compared with `RateLimitFilter`.
7. Canary: `dispatch-service` v1/v2 with a 90/10 `VirtualService` split, watched in Kiali.

## 7. Decisions and pitfalls
- **kind, not minikube:** it runs in the Docker Desktop we already use, starts in about 1 minute, and loads local
  images with `kind load` (no registry).
- **Sidecar mode, not ambient:** the brief and most docs/examples use sidecars, and Kiali shows them clearly.
  Ambient (ztunnel) uses less RAM. It's the fallback if memory is tight.
- **JWT is checked twice on purpose:** at the gateway (Istio) and in the app (`commons/sec`). The app check keeps
  the compose stack and the tests secure without a mesh.
- Postgres/Artemis speak their own TCP protocols. Envoy passes them through as TCP (Service ports named
  `tcp-*` + `appProtocol: tcp`, so Envoy does not try to sniff a server-first protocol). Both have sidecars, so strict
  mTLS and per-service-account policies apply to them too.
- `istioctl analyze` before every demo: it catches a `VirtualService` pointing at a missing host or subset.

## 8. Week 2: DoseRunner in the mesh
### What was built
| File | Purpose |
|---|---|
| `deploy/k8s/` | namespace (injection on), ConfigMap/Secret, Postgres + Artemis StatefulSets with PVCs, per service: **ServiceAccount** + Service + Deployment with probes on `/actuator/health/liveness\|readiness` (table in `deploy/k8s/README.md`) |
| `deploy/istio/doserunner/istio-install.yaml` | demo profile + an **OpenTelemetry tracing provider** (Jaeger OTLP 4317) + Envoy access logs |
| `deploy/istio/doserunner/telemetry.yaml` | mesh-wide tracing through that provider, 100 % sampling (demo) |
| `deploy/istio/doserunner/peer-authentication.yaml` | STRICT on the namespace; identity port 8081 PERMISSIVE (see "JWKS and istiod") |
| `deploy/istio/doserunner/gateway.yaml` | `Gateway` + `VirtualService`: `/auth`, `/admin`, `/.well-known` → identity · `/orders`, `/pharmacy`, `/formulary` → order · `/fleet` → dispatch · `/custody` → custody |
| `deploy/istio/doserunner/request-authentication.yaml` | JWT at the gateway: issuer `doserunner-identity`, identity's JWKS. No token → 403, bad token → 401, `/admin/**` needs the `ADMIN` role claim |
| `deploy/istio/doserunner/authorization-policies.yaml` | `allow-nothing` + explicit ALLOWs by SPIFFE identity (gateway → 4 APIs, order → dispatch gRPC, 5 SAs → Artemis, 4 SAs → Postgres) |
| `deploy/istio/up.sh` | one command: cluster, Istio, addons, images, ConfigMaps/Secret from repo files, manifests, policies |
| `deploy/istio/verify.sh` | 27 checks, exit code 0 = all pass (below) |
| `commons/.../trace/TraceContext` + `TraceHeaders{Rest,GrpcClient,GrpcServer}Interceptor` | the app forwards `traceparent` / `tracestate` / `x-request-id` on its outgoing HTTP and gRPC calls, so Envoy's spans join into one trace |

### Results (2026-12-01, `sh deploy/istio/verify.sh` → all 27 PASS)
| Check | Result |
|---|---|
| 7 pods (5 services, Postgres, Artemis) | `2/2` each |
| Gateway, no token / forged token / NURSE token | 403 / 401 / 200 |
| Gateway, `/admin/users` with NURSE / ADMIN token | 403 (at the edge) / 200 |
| Pod with a sidecar but an unknown SA → each service, dispatch gRPC 9090 | 403 `RBAC: access denied` |
| Same pod → Postgres 5432, Artemis 61616 | connection closed, `rbac_access_denied_matched_policy[none]` in the receiver's sidecar log |
| Pod **without** sidecar → order-service | connection reset (curl 56): strict mTLS |
| order-service → dispatch 9090 / identity JWKS / identity `/auth/me` | allowed (503, no gRPC server yet) / 200 / 403 |
| robot-sim → Artemis | open |

Week 1 flow inside the mesh: nurse login and `POST /orders` **through the gateway**, validation, then `OrderValidated` on
Artemis → dispatch → robot-sim `MissionCommand accepted`. The trace id was created by Envoy at the gateway
(`traceparent`), and it is the `traceId` in the JSON logs of order, dispatch and robot-sim **and** the trace id in Jaeger.
RAM: the kind node used **5.9 GB** with DoseRunner + the Bookinfo try-out + all addons.

### Decisions and pitfalls (week 2)
- **Postgres and Artemis are meshed**, not PERMISSIVE exceptions: that's what lets an `AuthorizationPolicy` say "only these
  service accounts open 61616 / 5432". Istio sees TCP there, not Artemis addresses: "only dispatch / robot-sim /
  ros-bridge on `robot.*`" has to be Artemis `security-settings` (per-user roles), on top of the mesh rule. To discuss with Gueddes.
- **TCP RBAC is checked on the first byte from the client.** Postgres is server-first, so a client that connects and waits
  looks "open" even when denied. `verify.sh` sends bytes and also checks the access log.
- **JWKS and istiod:** istiod (outside the mesh) fetches the JWKS in plain text. Strict mTLS on identity would block it,
  so port 8081 is PERMISSIVE, and identity's AuthorizationPolicy lets a caller without a mesh identity reach only
  `GET /.well-known/jwks.json` (public anyway). Checked: plain text → `/auth/me` = 403.
- **Order matters for RequestAuthentication:** if it is applied before identity answers, istiod keeps a placeholder key and
  every token gets 401 "Jwt verification fails" until its 20-min refresh. `up.sh` re-creates it after the rollout
  (also needed after `gen-jwt-key.sh --force`).
- `AuthorizationPolicy.selector` takes `matchLabels` only (no `matchExpressions`). The gateway rule is namespace-wide,
  scoped by port 8081–8084 instead.
- Istio 1.32 on k8s 1.37 uses **native sidecars** (istio-proxy is an init container with `restartPolicy: Always`), so the
  proxy is ready before the app starts. `holdApplicationUntilProxyStarts` is kept for older clusters.
- **Why not Micrometer Tracing / the OTel starter (yet):** it writes its own `traceId` into the MDC and would replace the
  one `CorrelationIdFilter` puts there. Without a mesh (compose, week 1 gate) those two ids differ and the gate's
  grep on `x-request-id` breaks. Header forwarding is what Istio asks of an app, and the Envoy spans are enough
  for the Kiali/Jaeger demo. In-app spans can come later, if `CorrelationIdFilter` then reads the id from the current span.
- For Chbel / Gueddes (I4): add `new TraceHeadersGrpcClientInterceptor()` to the FleetService stub, and wrap the server with
  `ServerInterceptors.intercept(service, new TraceHeadersGrpcServerInterceptor())`. Then the gRPC hop shows in Jaeger and
  in dispatch's logs with the same traceId.

### Week 3 (done)
| Item | Where | How |
|---|---|---|
| UI pages through the gateway | `gateway.yaml`, identity `UiSecurityConfiguration`, commons UI chain | one origin; identity's form login sets the `DR_TOKEN` cookie; the other services read it on `/ui/**` and redirect to `/login`. The gateway does not read the cookie, so an expired one never blocks `/login` |
| dispatch v1/v2 canary | `deploy/k8s/services/dispatch-service-v2.yaml`, `traffic.yaml` | two Deployments behind one Service (`version` label), `DISPATCH_STRATEGY` v1 / v2; 90/10 on gRPC `GetEta`, `/fleet` and `/ui/fleet`. Promote or roll back by editing the weights |
| timeouts, retries | `gateway.yaml`, `traffic.yaml` | gateway API routes 10 s with retries only where the request never reached the app (`connect-failure`, `refused-stream`, `unavailable`), so no POST is repeated. gRPC `GetEta` 1 s, 1 retry on `unavailable,connect-failure,refused-stream,reset`: with Resilience4j's 2 attempts that is at most 4 calls, not 9 ([ADR 0006](adr/0006-resilience-app-vs-mesh.md)) |
| outlier detection, connection pool | `traffic.yaml` | 3 consecutive 5xx eject a pod for 30 s, at most half the pool; 100 connections / 100 concurrent requests to dispatch, then 503 at once |
| fault injection (demo moment 1) | `demo/fault-dispatch.yaml` (not in the kustomization) | 5 s delay on 50 % of `GetEta`: the 1 s deadline fails them, order-service's breaker opens, orders show "ETA unknown". Undo with `kubectl apply -k deploy/istio/doserunner` |
| canary steps | `traffic.yaml` weights | 90/10, then 50/50, then 0/100 to promote; 100/0 to roll back |
| Envoy local rate limit | `traffic.yaml` (EnvoyFilter on the ingress gateway) | 120 requests / 10 s per gateway pod, then 429 with `x-local-rate-limit: true` |
| gRPC hop in traces | dispatch `FleetGrpcServer` | `TraceHeadersGrpcServerInterceptor` on the server (the client side was already wired) |
| Grafana | `up.sh` installs Istio's addons | the Istio mesh / service / workload dashboards ship with the addon |
| CI on kind | `.github/workflows/mesh.yml` | on demand and weekly: `up.sh` then `verify.sh` (step 5 checks the week 3 items) |
