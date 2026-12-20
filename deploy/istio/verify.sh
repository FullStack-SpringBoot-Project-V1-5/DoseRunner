#!/usr/bin/env sh
# Proves the Istio policies on the running kind cluster (after deploy/istio/up.sh).
#
#   sh deploy/istio/verify.sh            exit code 0 = every check passed
#
# 1. edge: no token → 403, forged token → 401, real token → 200, /admin with a NURSE token → 403
# 2. mesh: a pod with a sidecar but an unknown service account gets 403 (HTTP) or a closed connection (TCP)
# 3. mTLS: a pod without a sidecar (plain text) is reset by the receiving Envoy
# 4. allowed paths still work: order-service may open dispatch's gRPC port, not identity's /auth/me
# 5. week 3: UI pages need the DR_TOKEN cookie, dispatch v1/v2 run their strategies, the gateway rate-limits bursts
# Needs: kubectl, curl. Test pods are deleted at the end.
set -u

NS=doserunner
PORT=${GATEWAY_PORT:-18080}
PASSWORD="${DOSERUNNER_DEMO_PASSWORD:-DoseRunner-2026}"
fail=0

ok()   { printf '  \033[32mPASS\033[0m %s\n' "$*"; }
ko()   { printf '  \033[31mFAIL\033[0m %s\n' "$*"; fail=1; }
step() { printf '\n==> %s\n' "$*"; }
expect() { # expect <wanted> <got> <label>
  [ "$2" = "$1" ] && ok "$3 → $2" || ko "$3 → expected $1, got $2"
}

PF_PID=
cleanup() {
  [ -n "$PF_PID" ] && kill "$PF_PID" 2>/dev/null
  kubectl -n "$NS" delete pod verify-intruder verify-plaintext --ignore-not-found --wait=false >/dev/null 2>&1
  kubectl -n "$NS" delete serviceaccount verify-intruder --ignore-not-found >/dev/null 2>&1
}
trap cleanup EXIT

step "0. Every DoseRunner pod runs with its sidecar (READY 2/2)"
kubectl -n "$NS" get pods -l 'app,!run' --no-headers | while read -r name ready status _; do
  case "$name" in verify-*) continue ;; esac
  [ "$ready" = "2/2" ] && [ "$status" = Running ] && ok "$name $ready" || ko "$name $ready $status"
done

step "Test pods: verify-intruder (sidecar, unknown service account), verify-plaintext (no sidecar)"
# leftovers of an interrupted run would make 'apply' patch a terminating pod
kubectl -n "$NS" delete pod verify-intruder verify-plaintext --ignore-not-found --wait=true >/dev/null 2>&1
kubectl -n "$NS" create serviceaccount verify-intruder --dry-run=client -o yaml | kubectl apply -f - >/dev/null
kubectl apply -f - >/dev/null <<EOF
apiVersion: v1
kind: Pod
metadata:
  name: verify-intruder
  namespace: $NS
  labels: { run: verify }
  annotations: { proxy.istio.io/config: '{ "holdApplicationUntilProxyStarts": true }' }
spec:
  serviceAccountName: verify-intruder
  containers:
    - { name: curl, image: curlimages/curl:8.17.0, command: ["sleep", "3600"] }
---
apiVersion: v1
kind: Pod
metadata:
  name: verify-plaintext
  namespace: $NS
  labels: { run: verify, sidecar.istio.io/inject: "false" }
spec:
  containers:
    - { name: curl, image: curlimages/curl:8.17.0, command: ["sleep", "3600"] }
EOF
kubectl -n "$NS" wait --for=condition=Ready pod/verify-intruder pod/verify-plaintext --timeout=120s >/dev/null

# HTTP status seen from a pod (000 = no HTTP answer)
http_from() { kubectl -n "$NS" exec "$1" -c "$2" -- curl -s -o /dev/null -w '%{http_code}' --max-time 5 "$3" 2>/dev/null; }
# Raw TCP: send a few bytes, then print curl's exit code. 28 = the connection stayed open until the timeout
# (allowed). Anything else = closed by the receiving Envoy. Envoy's TCP RBAC decides on the first byte from the
# client, and Postgres is server-first, so a client that only connects is never checked: we have to send data.
tcp_from() { # tcp_from <pod> <container> <host:port>
  kubectl -n "$NS" exec "$1" -c "$2" -- sh -c "printf 'hello\r\n' | curl -s --max-time 3 telnet://$3 >/dev/null 2>&1; echo \$?"
}
# The receiving sidecar's access log names the RBAC denial (meshConfig.accessLogFile in istio-install.yaml)
denied_in_log() { # denied_in_log <receiving pod> <caller pod>
  ip=$(kubectl -n "$NS" get pod "$2" -o jsonpath='{.status.podIP}')
  kubectl -n "$NS" logs "$1" -c istio-proxy --since=2m | grep 'rbac_access_denied' | grep -q "$ip:"
}

step "1. Edge (ingress gateway): RequestAuthentication + AuthorizationPolicy"
kubectl -n istio-system port-forward svc/istio-ingressgateway "$PORT:80" >/dev/null 2>&1 &
PF_PID=$!
i=0; until curl -s -o /dev/null "localhost:$PORT" || [ $i -ge 20 ]; do sleep 0.5; i=$((i + 1)); done
GW="localhost:$PORT"
token() {
  curl -s -X POST "$GW/auth/login" -H 'Content-Type: application/json' \
       -d "{\"username\":\"$1\",\"password\":\"$PASSWORD\"}" | sed -E 's/.*"accessToken":"([^"]+)".*/\1/'
}
expect 200 "$(curl -s -o /dev/null -w '%{http_code}' "$GW/.well-known/jwks.json")" "GET /.well-known/jwks.json, no token"
NURSE=$(token nurse); ADMIN=$(token admin)
[ "${#NURSE}" -gt 100 ] && ok "POST /auth/login (nurse) through the gateway → JWT" || ko "nurse login through the gateway failed"
expect 403 "$(curl -s -o /dev/null -w '%{http_code}' "$GW/formulary")" "GET /formulary, no token"
expect 401 "$(curl -s -o /dev/null -w '%{http_code}' -H 'Authorization: Bearer eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ4In0.c2ln' "$GW/formulary")" "GET /formulary, forged token"
expect 200 "$(curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $NURSE" "$GW/formulary")" "GET /formulary, NURSE token"
expect 403 "$(curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $NURSE" "$GW/admin/users")" "GET /admin/users, NURSE token (denied at the edge)"
expect 200 "$(curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $ADMIN" "$GW/admin/users")" "GET /admin/users, ADMIN token"

step "2. Inside the mesh: unknown service account (verify-intruder) is refused"
for target in identity-service:8081/auth/me order-service:8082/orders dispatch-service:8083/ui/fleet custody-service:8084/custody/public-key; do
  expect 403 "$(http_from verify-intruder curl "http://$target")" "intruder → $target"
done
expect 403 "$(kubectl -n "$NS" exec verify-intruder -c curl -- curl -s -o /dev/null -w '%{http_code}' --max-time 5 --http2-prior-knowledge http://dispatch-service:9090/ 2>/dev/null)" "intruder → dispatch-service:9090 (gRPC)"
for target in postgres-0:postgres:5432 artemis-0:artemis:61616; do
  pod=${target%%:*}; hostport=${target#*:}
  code=$(tcp_from verify-intruder curl "$hostport")
  if [ -n "$code" ] && [ "$code" != 28 ] && denied_in_log "$pod" verify-intruder; then ok "intruder → $hostport: closed by RBAC (curl exit $code, rbac_access_denied in $pod's sidecar log)"
  else ko "intruder → $hostport: not denied (curl exit $code)"; fi
done

step "3. Strict mTLS: a pod without a sidecar talks plain text and is reset"
code=$(kubectl -n "$NS" exec verify-plaintext -c curl -- curl -s -o /dev/null --max-time 5 http://order-service:8082/actuator/health >/dev/null 2>&1; echo $?)
[ -n "$code" ] && [ "$code" != 0 ] && ok "plaintext → order-service:8082: refused (curl exit $code)" || ko "plaintext → order-service:8082 answered"
expect 200 "$(http_from verify-plaintext curl http://identity-service:8081/.well-known/jwks.json)" "plaintext → identity /.well-known/jwks.json (the one PERMISSIVE path, used by istiod)"
expect 403 "$(http_from verify-plaintext curl http://identity-service:8081/auth/me)" "plaintext → identity /auth/me"

step "4. Allowed callers still get through"
code=$(kubectl -n "$NS" exec deploy/order-service -c app -- curl -s -o /dev/null -w '%{http_code}' --max-time 5 --http2-prior-knowledge http://dispatch-service:9090/ 2>/dev/null)
[ -n "$code" ] && [ "$code" != 403 ] && [ "$code" != 000 ] && ok "order-service → dispatch-service:9090 not denied by RBAC (HTTP $code; 503 until the gRPC server exists)" \
                   || ko "order-service → dispatch-service:9090 denied"
expect 200 "$(http_from deploy/order-service app http://identity-service:8081/.well-known/jwks.json)" "order-service → identity JWKS"
expect 403 "$(http_from deploy/order-service app http://identity-service:8081/auth/me)" "order-service → identity /auth/me (not its business)"
code=$(tcp_from deploy/robot-sim app artemis:61616)
[ "$code" = 28 ] && ok "robot-sim → artemis:61616: connection open" || ko "robot-sim → artemis:61616: closed (curl exit $code)"

step "5. Week 3: UI login, dispatch canary, gateway rate limit"
expect 302 "$(curl -s -o /dev/null -w '%{http_code}' "$GW/ui/orders/new")" "GET /ui/orders/new, no cookie → redirect to /login"
expect 200 "$(curl -s -o /dev/null -w '%{http_code}' -H "Cookie: DR_TOKEN=$NURSE" "$GW/ui/orders/new")" "GET /ui/orders/new, NURSE cookie"
expect 403 "$(curl -s -o /dev/null -w '%{http_code}' -H "Cookie: DR_TOKEN=$NURSE" "$GW/ui/audit")" "GET /ui/audit, NURSE cookie (auditor page)"
expect 200 "$(curl -s -o /dev/null -w '%{http_code}' "$GW/login")" "GET /login, no token"
info=$(kubectl -n "$NS" exec deploy/dispatch-service-v2 -c app -- curl -s --max-time 5 http://localhost:8083/actuator/info 2>/dev/null)
case "$info" in *'"version":"v2"'*) ok "dispatch-service-v2 runs strategy v2";; *) ko "dispatch-service-v2 does not report strategy v2: $info";; esac
info=$(kubectl -n "$NS" exec deploy/dispatch-service -c app -- curl -s --max-time 5 http://localhost:8083/actuator/info 2>/dev/null)
case "$info" in *'"version":"v1"'*) ok "dispatch-service (v1) runs strategy v1";; *) ko "dispatch-service does not report strategy v1: $info";; esac
subsets=$(kubectl -n "$NS" get destinationrule dispatch-service -o jsonpath='{.spec.subsets[*].name}' 2>/dev/null)
[ "$subsets" = "v1 v2" ] && ok "DestinationRule dispatch-service has subsets v1 and v2" || ko "dispatch subsets: '$subsets'"
limited=0
for _ in $(seq 1 200); do
  [ "$(curl -s -o /dev/null -w '%{http_code}' "$GW/.well-known/jwks.json")" = 429 ] && { limited=1; break; }
done
[ "$limited" = 1 ] && ok "gateway local rate limit answers 429 under a burst" || ko "no 429 after 200 quick requests"

echo
if [ "$fail" -eq 0 ]; then printf '\033[32mIstio policies verified.\033[0m\n'; else printf '\033[31mSome checks failed.\033[0m\n'; fi
exit "$fail"
