#!/usr/bin/env sh
# DoseRunner in kind, every pod with an Envoy sidecar, strict mTLS, JWT at the gateway, zero-trust policies,
# and (week 3) the dispatch v1/v2 canary, timeouts, retries, outlier detection and the gateway rate limit.
#
#   ISTIO_HOME=~/tools/istio-1.32.0 sh deploy/istio/up.sh          # SKIP_BUILD=1 to reuse the images already in kind
#   sh deploy/istio/verify.sh                                       # then check the policies
#
# Needs on PATH: docker, kind, kubectl, istioctl, openssl. ISTIO_HOME = unzipped Istio release (samples/addons).
# Re-running it is safe (everything is apply / install in place). Tear down: kind delete cluster --name doserunner
set -eu

: "${ISTIO_HOME:?set ISTIO_HOME to the unzipped Istio release, e.g. ~/tools/istio-1.32.0}"
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
CLUSTER=doserunner
NS=doserunner
SERVICES="identity-service order-service dispatch-service custody-service robot-sim"

step() { printf '\n==> %s\n' "$*"; }

step "kind cluster '$CLUSTER'"
if kind get clusters | grep -qx "$CLUSTER"; then echo "already exists, reusing it"
else kind create cluster --config "$HERE/kind-config.yaml"; fi
kubectl config use-context "kind-$CLUSTER"

step "Istio (demo profile + OpenTelemetry tracing provider) and addons"
istioctl install -f "$HERE/doserunner/istio-install.yaml" -y
kubectl apply -f "$ISTIO_HOME/samples/addons"

if [ "${SKIP_BUILD:-0}" != 1 ]; then
  step "Images (same Dockerfiles as compose) → kind"
  docker compose -f "$ROOT/deploy/compose/docker-compose.yml" build $SERVICES
  for s in $SERVICES; do kind load docker-image "doserunner/$s:dev" --name "$CLUSTER"; done
fi

step "Namespace, and the ConfigMaps / Secret built from repo files"
kubectl apply -f "$ROOT/deploy/k8s/namespace.yaml"
sh "$ROOT/deploy/compose/gen-jwt-key.sh"   # keeps the existing key
apply_generated() { kubectl -n "$NS" create "$@" --dry-run=client -o yaml | kubectl apply -f -; }
apply_generated configmap postgres-init --from-file="$ROOT/deploy/compose/postgres/init-databases.sh"
apply_generated configmap artemis-config \
  --from-file="$ROOT/deploy/artemis/broker.xml" --from-file="$ROOT/deploy/artemis/start-broker.sh"
apply_generated secret generic identity-jwt-key --from-file=private.pem="$ROOT/deploy/compose/secrets/jwt-private.pem"

step "DoseRunner workloads, then the Istio policies"
# Week 3 pinned dispatch v1's selector to version=v1 (v2 runs beside it). A selector is immutable, so a cluster
# created before that needs the old Deployment removed once.
if [ "$(kubectl -n "$NS" get deployment dispatch-service -o jsonpath='{.spec.selector.matchLabels.version}' 2>/dev/null)" = "" ] \
   && kubectl -n "$NS" get deployment dispatch-service >/dev/null 2>&1; then
  kubectl -n "$NS" delete deployment dispatch-service
fi
kubectl apply -k "$ROOT/deploy/k8s"
kubectl apply -k "$HERE/doserunner"
kubectl -n "$NS" rollout status statefulset/postgres --timeout=300s
kubectl -n "$NS" rollout status statefulset/artemis --timeout=300s
for s in $SERVICES dispatch-service-v2; do kubectl -n "$NS" rollout status "deployment/$s" --timeout=400s; done

step "RequestAuthentication again, now that identity serves its JWKS"
# istiod fetches the JWKS when the RequestAuthentication appears. If identity was not up yet, istiod keeps a
# placeholder key (every token → 401 "Jwt verification fails") until its 20-minute refresh. Re-creating it forces
# a fresh fetch. A new JWT key (gen-jwt-key.sh --force) needs the same step.
kubectl -n istio-system delete requestauthentication doserunner-jwt --ignore-not-found
kubectl apply -f "$HERE/doserunner/request-authentication.yaml"

step "Checks"
istioctl analyze -n "$NS"
kubectl -n "$NS" get pods    # every pod must show READY 2/2 (app + istio-proxy)

cat <<'MSG'

Done. Next:
  kubectl port-forward -n istio-system svc/istio-ingressgateway 8080:80
  curl -s -X POST localhost:8080/auth/login -H 'Content-Type: application/json' \
       -d '{"username":"nurse","password":"DoseRunner-2026"}'
  open http://localhost:8080/login            # one login for every UI page (DR_TOKEN cookie)
  sh deploy/istio/verify.sh
  istioctl dashboard kiali | jaeger | grafana   # Grafana ships the Istio mesh/service/workload dashboards
MSG
