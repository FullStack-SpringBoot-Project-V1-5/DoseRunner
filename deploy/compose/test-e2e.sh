#!/usr/bin/env bash
# Week 1-2 end-to-end test on the running compose stack. Every check reads real state: HTTP APIs, the four
# PostgreSQL databases, the Artemis broker and the service logs. Nothing is mocked.
#
#   sh deploy/compose/gen-jwt-key.sh                                  (once)
#   docker compose -f deploy/compose/docker-compose.yml up -d --build --wait
#   bash deploy/compose/test-e2e.sh            # all scenarios
#   bash deploy/compose/test-e2e.sh happy A B  # a subset
#
# Scenarios C, G and H stop and restart containers; the script restores them before it exits.
# Needs: bash, curl, python3, docker compose. Exit code 0 = every executed check passed.
set -uo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
COMPOSE="docker compose -f $HERE/docker-compose.yml"
PASSWORD="${DOSERUNNER_DEMO_PASSWORD:-DoseRunner-2026}"
ARTEMIS_USER="${ARTEMIS_USER:-artemis}"
ARTEMIS_PASSWORD="${ARTEMIS_PASSWORD:-artemis}"
PY=python3; command -v python3 >/dev/null 2>&1 && python3 -c 1 2>/dev/null || PY=python
RUN_ID="e2e-$(date +%s)"
ORDER_URL=localhost:8082 IDENTITY_URL=localhost:8081 FLEET_URL=localhost:8083 CUSTODY_URL=localhost:8084 SIM_URL=localhost:8085

passed=0 failed=0 skipped=0
ok()   { printf '  \033[32mPASS\033[0m %s\n' "$*"; passed=$((passed + 1)); }
ko()   { printf '  \033[31mFAIL\033[0m %s\n' "$*"; failed=$((failed + 1)); }
skip() { printf '  \033[33mSKIP\033[0m %s\n' "$*"; skipped=$((skipped + 1)); }
step() { printf '\n==> %s\n' "$*"; }
check() { local what=$1; shift; if "$@"; then ok "$what"; else ko "$what"; fi; }
eq() { [ "$1" = "$2" ] || { printf '       expected [%s] got [%s]\n' "$2" "$1"; return 1; }; }

js() { $PY -c 'import json,sys
d=json.load(sys.stdin)
v=eval(sys.argv[1],{"d":d})
print("" if v is None else (json.dumps(v) if isinstance(v,(dict,list)) else v))' "$1"; }

# api METHOD PATH TOKEN TRACE [JSON] -> CODE, BODY
api() {
  local method=$1 url=$2 token=$3 trace=$4 data=${5:-} out
  local args=(-s -m 15 -X "$method" "$url" -H "x-request-id: $trace" -w '\n%{http_code}')
  [ -n "$token" ] && args+=(-H "Authorization: Bearer $token")
  [ -n "$data" ] && args+=(-H 'Content-Type: application/json' -d "$data")
  out=$(curl "${args[@]}")
  CODE=$(printf '%s' "$out" | tail -n1)
  BODY=$(printf '%s' "$out" | sed '$d')
}

sql() { $COMPOSE exec -T postgres psql -U "${POSTGRES_USER:-postgres}" -d "$1" -tAc "$2" 2>/dev/null | tr -d '\r'; }

# wait_until SECONDS DESCRIPTION 'shell condition' : polls once per second until the condition holds.
wait_until() {
  local limit=$1 what=$2 cond=$3 i=0
  until eval "$cond"; do
    i=$((i + 1))
    if [ $i -ge "$limit" ]; then ko "$what (not reached within ${limit}s)"; return 1; fi
    sleep 1
  done
  ok "$what"
}

token() {   # USER [TRACE]
  api POST "$IDENTITY_URL/auth/login" "" "${2:-$RUN_ID-login}" "{\"username\":\"$1\",\"password\":\"$PASSWORD\"}"
  printf '%s' "$BODY" | js 'd.get("accessToken")' 2>/dev/null
}

order_status() { sql orders "SELECT status FROM medication_order WHERE id='$1'"; }
order_robot()  { sql orders "SELECT coalesce(robot_id,'') FROM medication_order WHERE id='$1'"; }
dlq_count() {
  MSYS_NO_PATHCONV=1 $COMPOSE exec -T artemis /var/lib/artemis-instance/bin/artemis queue stat --silent --user "$ARTEMIS_USER" \
    --password "$ARTEMIS_PASSWORD" --queueName DLQ 2>/dev/null | tr -d '\r' | awk -F'|' '$2 ~ /DLQ/ {gsub(/ /,"",$5); print $5}' | head -n1
}
stomp() { $PY "$HERE/e2e/stomp_send.py" --user "$ARTEMIS_USER" --password "$ARTEMIS_PASSWORD" "$@"; }
in_logs() { $COMPOSE logs --no-log-prefix "$1" 2>/dev/null | grep -q -- "$2"; }

# place_order TRACE WARD -> ORDER
place_order() {
  api POST "$ORDER_URL/orders" "$NURSE" "$1" \
    "{\"patientRef\":\"P-$RUN_ID\",\"drugCode\":\"PARA-500\",\"qty\":1,\"ward\":\"$2\",\"room\":\"214\"}"
  ORDER=$(printf '%s' "$BODY" | js 'd.get("id")' 2>/dev/null)
}
validate() { api POST "$ORDER_URL/pharmacy/orders/$1/validate" "$PHARMACIST" "$2"; }
deliver_through() {   # ORDER TRACE: pickup + delivery once the order is ASSIGNED
  local robot; robot=$(order_robot "$1")
  api POST "$ORDER_URL/pharmacy/orders/$1/pickup" "$PHARMACIST" "$2" "{\"robotId\":\"$robot\"}"
  api POST "$ORDER_URL/orders/$1/delivery" "$NURSE" "$2" "{\"robotId\":\"$robot\"}"
}

restore_stack() { $COMPOSE up -d --wait >/dev/null 2>&1; }
trap restore_stack EXIT

login_all() {
  NURSE=$(token nurse); PHARMACIST=$(token pharmacist); OPERATOR=$(token operator); AUDITOR=$(token auditor)
}

# ----------------------------------------------------------------------------------------------------------
scenario_happy() {
  step "HAPPY PATH (traceId $RUN_ID-happy)"
  local T="$RUN_ID-happy"
  for svc in identity-service order-service dispatch-service custody-service robot-sim postgres artemis; do
    check "1. $svc is healthy" eq "$($COMPOSE ps --format '{{.Health}}' "$svc" 2>/dev/null)" "healthy"
  done
  NURSE=$(token nurse "$T")
  check "2. every role gets an RS256 JWT" test "${#NURSE}" -gt 100 -a "${#PHARMACIST}" -gt 100 -a "${#OPERATOR}" -gt 100 -a "${#AUDITOR}" -gt 100

  api GET "$FLEET_URL/actuator/info" "" "$T"
  PLANNER=$(printf '%s' "$BODY" | js 'd["routing"]["planner"]')
  check "3. dispatch routes with the native FFM A* planner" eq "$PLANNER" "native"
  check "3b. dispatch strategy is reported" test -n "$(printf '%s' "$BODY" | js 'd["strategy"]["implementation"]')"

  place_order "$T" CARDIO-2; HAPPY_ORDER=$ORDER
  check "4. nurse places an order: 201" eq "$CODE" "201"
  check "4b. order row is PLACED in the orders DB" eq "$(order_status "$HAPPY_ORDER")" "PLACED"
  wait_until 15 "5. OrderPlaced left the transactional outbox" \
    '[ "$(sql orders "SELECT count(*) FROM order_event_outbox WHERE order_id='"'$HAPPY_ORDER'"' AND sent_at IS NOT NULL")" = 1 ]'

  validate "$HAPPY_ORDER" "$T"
  check "6. pharmacist validates through the REST API: 200" eq "$CODE" "200"
  wait_until 30 "7. dispatch consumed OrderValidated and created a mission" \
    '[ "$(sql fleet "SELECT count(*) FROM missions WHERE order_id='"'$HAPPY_ORDER'"'")" = 1 ]'
  wait_until 30 "8. order-service accepted the proposal: order ASSIGNED" '[ "$(order_status "$HAPPY_ORDER")" = ASSIGNED ]'
  HAPPY_ROBOT=$(order_robot "$HAPPY_ORDER")
  local eta; eta=$(sql orders "SELECT eta_seconds FROM medication_order WHERE id='$HAPPY_ORDER'")
  if [ "$PLANNER" = native ]; then
    check "9. ETA comes from the A* path around the wall (23 s, Manhattan would say 15)" eq "$eta" "23"
  else
    skip "9. A* ETA check needs DISPATCH_ROUTING_PLANNER=native (got $PLANNER, eta $eta)"
  fi
  wait_until 20 "10. MissionCommand published only after acceptance (command READY and sent)" \
    '[ "$(sql fleet "SELECT count(*) FROM dispatch_outbox WHERE order_id='"'$HAPPY_ORDER'"' AND command_state='"'READY'"' AND sent_at IS NOT NULL")" = 1 ]'
  wait_until 20 "11. robot-sim accepted the mission for $HAPPY_ROBOT" 'in_logs robot-sim "$T"'
  local start; start=$(sql fleet "SELECT x||','||y FROM robots WHERE id='$HAPPY_ROBOT'")
  wait_until 20 "12. telemetry moves $HAPPY_ROBOT in the fleet DB (from $start)" \
    '[ "$(sql fleet "SELECT x||'"','"'||y FROM robots WHERE id='"'$HAPPY_ROBOT'"'")" != "$start" ]'

  api POST "$ORDER_URL/pharmacy/orders/$HAPPY_ORDER/pickup" "$PHARMACIST" "$T" "{\"robotId\":\"$HAPPY_ROBOT\"}"
  check "13. pharmacist confirms pickup: PICKED_UP" eq "$(order_status "$HAPPY_ORDER")" "PICKED_UP"
  api POST "$ORDER_URL/orders/$HAPPY_ORDER/delivery" "$NURSE" "$T" "{\"robotId\":\"$HAPPY_ROBOT\"}"
  check "14. nurse confirms delivery: DELIVERED" eq "$(order_status "$HAPPY_ORDER")" "DELIVERED"
  wait_until 20 "15. dispatch completed the mission and released $HAPPY_ROBOT" \
    '[ "$(sql fleet "SELECT m.status||r.status FROM missions m JOIN robots r ON r.id=m.robot_id WHERE m.order_id='"'$HAPPY_ORDER'"'")" = COMPLETEDIDLE ]'

  wait_until 20 "16. custody signed 5 links (placed, validated, assigned, pickup, delivery)" \
    '[ "$(sql custody "SELECT string_agg(type, '"','"' ORDER BY seq) FROM custody_event WHERE order_id='"'$HAPPY_ORDER'"'")" = ORDER_PLACED,ORDER_VALIDATED,ROBOT_ASSIGNED,PICKUP_CONFIRMED,DELIVERY_CONFIRMED ]'
  api GET "$CUSTODY_URL/custody/orders/$HAPPY_ORDER/verify" "$AUDITOR" "$T"
  check "16b. auditor verifies the chain: valid" eq "$(printf '%s' "$BODY" | js 'd["valid"]')" "True"

  for svc in identity-service order-service dispatch-service robot-sim custody-service; do
    check "17. $svc logged traceId $T" in_logs "$svc" "$T"
  done
  check "17b. no order event left in the outbox" eq "$(sql orders "SELECT count(*) FROM order_event_outbox WHERE sent_at IS NULL")" "0"
}

scenario_A() {
  step "A. Unauthorized and forbidden calls (401 / 403 as ApiError with traceId)"
  local T="$RUN_ID-A"
  api POST "$ORDER_URL/orders" "" "$T" '{"patientRef":"P","drugCode":"PARA-500","qty":1,"ward":"CARDIO-2","room":"1"}'
  check "no token: 401" eq "$CODE" "401"
  check "401 body carries the traceId" eq "$(printf '%s' "$BODY" | js 'd.get("traceId")')" "$T"
  api POST "$ORDER_URL/orders" "$PHARMACIST" "$T" '{"patientRef":"P","drugCode":"PARA-500","qty":1,"ward":"CARDIO-2","room":"1"}'
  check "pharmacist placing an order: 403" eq "$CODE" "403"
  api GET "$CUSTODY_URL/custody/orders/${HAPPY_ORDER:-x}/verify" "$NURSE" "$T"
  check "nurse verifying custody: 403" eq "$CODE" "403"
  api GET "$FLEET_URL/fleet/robots" "$NURSE" "$T"
  check "nurse reading the fleet: 403" eq "$CODE" "403"
  api GET "$FLEET_URL/fleet/robots" "${NURSE}tampered" "$T"
  check "forged token: 401" eq "$CODE" "401"
  api POST "$ORDER_URL/orders" "$NURSE" "$T" '{"patientRef":'
  check "malformed JSON: 400, not 500" eq "$CODE" "400"
}

scenario_B() {
  step "B. Duplicate events replayed byte-for-byte over the broker"
  [ -n "${HAPPY_ORDER:-}" ] || { skip "B needs the happy path order"; return; }
  local T="$RUN_ID-B" before_dlq row hex eid links
  before_dlq=$(dlq_count)
  row=$(sql orders "SELECT event_id||' '||encode(payload,'hex') FROM order_event_outbox WHERE order_id='$HAPPY_ORDER' AND event_type='DeliveryConfirmed'")
  eid=${row%% *}; hex=${row#* }
  links=$(sql custody "SELECT count(*) FROM custody_event WHERE order_id='$HAPPY_ORDER'")
  for _ in 1 2; do
    stomp --address doserunner.events --hex "$hex" --header eventType=DeliveryConfirmed \
      --header "orderId=$HAPPY_ORDER" --header "traceId=$T"
  done
  row=$(sql fleet "SELECT assignment_event_id||' '||encode(assigned,'hex') FROM dispatch_outbox WHERE order_id='$HAPPY_ORDER'")
  local aid=${row%% *} ahex=${row#* }
  stomp --address doserunner.events --hex "$ahex" --header eventType=RobotAssigned \
    --header "orderId=$HAPPY_ORDER" --header "traceId=$T"
  wait_until 20 "replayed messages were consumed by every queue" \
    '[ "$($COMPOSE logs --no-log-prefix order-service dispatch-service custody-service 2>/dev/null | grep -c -- "$T")" -ge 3 ]'
  check "dispatch inbox kept one row for DeliveryConfirmed $eid" eq "$(sql fleet "SELECT count(*) FROM dispatch_inbox WHERE event_id='$eid'")" "1"
  check "order-service kept one processed row for RobotAssigned $aid" eq "$(sql orders "SELECT count(*) FROM processed_event WHERE event_id='$aid'")" "1"
  check "custody chain still has $links links" eq "$(sql custody "SELECT count(*) FROM custody_event WHERE order_id='$HAPPY_ORDER'")" "$links"
  check "order is still DELIVERED" eq "$(order_status "$HAPPY_ORDER")" "DELIVERED"
  check "mission is still COMPLETED (one mission)" eq "$(sql fleet "SELECT string_agg(status, ',') FROM missions WHERE order_id='$HAPPY_ORDER'")" "COMPLETED"
  check "no duplicate went to the DLQ" eq "$(dlq_count)" "$before_dlq"
}

scenario_E() {
  step "E. Poison message: retried, then dead-lettered, without blocking the queue"
  local T="$RUN_ID-E" before; before=$(dlq_count)
  stomp --address doserunner.events --text "not avro at all" --header eventType=OrderValidated \
    --header "orderId=00000000-0000-0000-0000-00000000dead" --header "traceId=$T"
  wait_until 60 "poison message reached the DLQ (was ${before:-?})" '[ "${before:-0}" -lt "$(dlq_count || echo 0)" ]'
  api GET "$FLEET_URL/fleet/dlq" "$OPERATOR" "$T"
  check "operator sees the DLQ through /fleet/dlq" eq "$CODE" "200"
  check "no mission was created for the poison order" eq "$(sql fleet "SELECT count(*) FROM missions WHERE order_id='00000000-0000-0000-0000-00000000dead'")" "0"
}

scenario_D() {
  step "D. Robot failure: battery below 5% aborts the mission and a replacement robot takes over"
  local T="$RUN_ID-D" first second
  place_order "$T" ICU-1; local O=$ORDER
  validate "$O" "$T"
  wait_until 30 "order assigned" '[ "$(order_status "$O")" = ASSIGNED ]' || return
  first=$(order_robot "$O")
  api POST "$SIM_URL/sim/robots/$first/battery?level=3" "" "$T"
  check "fault injected on $first (battery 3%)" eq "$CODE" "200"
  wait_until 30 "dispatch aborted the mission and took $first offline" \
    '[ "$(sql fleet "SELECT status FROM robots WHERE id='"'$first'"'")" = OFFLINE ]'
  wait_until 30 "a replacement robot was accepted for the same order" \
    '[ "$(order_status "$O")" = ASSIGNED ] && [ -n "$(order_robot "$O")" ] && [ "$(order_robot "$O")" != "$first" ]'
  second=$(order_robot "$O")
  check "missions: one ABORTED ($first), one ASSIGNED ($second)" eq \
    "$(sql fleet "SELECT string_agg(robot_id||':'||status, ',' ORDER BY status) FROM missions WHERE order_id='$O'")" \
    "$first:ABORTED,$second:ASSIGNED"
  wait_until 20 "custody recorded MISSION_ABORTED" \
    '[ "$(sql custody "SELECT count(*) FROM custody_event WHERE order_id='"'$O'"' AND type='"'MISSION_ABORTED'"'")" = 1 ]'
  deliver_through "$O" "$T"
  check "replacement completes the delivery" eq "$(order_status "$O")" "DELIVERED"
}

scenario_CG() {
  step "C+G. Dispatch outage: placing works, ETA degrades fast, timeout wins the race, late proposal is refused"
  local T="$RUN_ID-C" start elapsed
  ORDER_DISPATCH_TIMEOUT=PT10S $COMPOSE up -d --wait order-service >/dev/null 2>&1
  $COMPOSE stop dispatch-service >/dev/null 2>&1
  place_order "$T" CARDIO-2; local O=$ORDER
  check "G. order placed while dispatch is down: 201" eq "$CODE" "201"
  validate "$O" "$T"
  start=$(date +%s); api GET "$ORDER_URL/orders/$O/eta" "$NURSE" "$T"; elapsed=$(( $(date +%s) - start ))
  check "G. ETA answers 200 while gRPC is down" eq "$CODE" "200"
  check "G. ETA source is UNAVAILABLE (circuit breaker / deadline)" eq "$(printf '%s' "$BODY" | js 'd["source"]')" "UNAVAILABLE"
  check "G. ETA answered within 3 s (took ${elapsed}s)" test "$elapsed" -le 3
  wait_until 40 "C. scheduled DispatchTimedOut moved the order to MANUAL_DELIVERY" '[ "$(order_status "$O")" = MANUAL_DELIVERY ]'
  $COMPOSE up -d --wait dispatch-service >/dev/null 2>&1
  wait_until 60 "C. dispatch consumed both the late OrderValidated and the TIMED_OUT decision" \
    '[ "$(sql fleet "SELECT count(*) FROM dispatch_inbox WHERE order_id='"'$O'"'")" -ge 2 ]'
  if [ "$(sql fleet "SELECT count(*) FROM dispatch_outbox WHERE order_id='$O'")" = 0 ]; then
    ok "C. decision arrived first: dispatch recorded the validation and proposed nothing"
  else
    check "C. validation arrived first: the late proposal was suppressed" eq \
      "$(sql fleet "SELECT string_agg(command_state, ',') FROM dispatch_outbox WHERE order_id='$O'")" "SUPPRESSED"
  fi
  check "C. no MissionCommand for the timed-out order" eq "$(sql fleet "SELECT count(*) FROM dispatch_outbox WHERE order_id='$O' AND command_state='READY'")" "0"
  check "C. the reserved robot went back to work (no mission left ASSIGNED)" eq "$(sql fleet "SELECT count(*) FROM missions WHERE order_id='$O' AND status='ASSIGNED'")" "0"
  $COMPOSE up -d --wait order-service >/dev/null 2>&1
}

scenario_H() {
  step "H. Restart recovery: custody down + broker restart, nothing lost"
  local T="$RUN_ID-H"
  $COMPOSE stop custody-service >/dev/null 2>&1
  place_order "$T" CARDIO-2; local O=$ORDER
  validate "$O" "$T"
  wait_until 30 "order assigned while custody is down" '[ "$(order_status "$O")" = ASSIGNED ]' || return
  $COMPOSE restart artemis >/dev/null 2>&1
  wait_until 60 "broker back and healthy" '[ "$($COMPOSE ps --format "{{.Health}}" artemis)" = healthy ]'
  deliver_through "$O" "$T"
  check "saga still completes after the broker restart" eq "$(order_status "$O")" "DELIVERED"
  wait_until 30 "order outbox drained after reconnect" '[ "$(sql orders "SELECT count(*) FROM order_event_outbox WHERE sent_at IS NULL")" = 0 ]'
  $COMPOSE up -d --wait custody-service >/dev/null 2>&1
  wait_until 60 "custody caught up from its durable queue: 5 links" \
    '[ "$(sql custody "SELECT count(*) FROM custody_event WHERE order_id='"'$O'"'")" = 5 ]'
  api GET "$CUSTODY_URL/custody/orders/$O/verify" "$AUDITOR" "$T"
  check "recovered chain verifies" eq "$(printf '%s' "$BODY" | js 'd["valid"]')" "True"
}

scenario_F() {
  step "F. Custody tampering: a direct SQL edit is detected and located"
  [ -n "${HAPPY_ORDER:-}" ] || { skip "F needs the happy path order"; return; }
  local T="$RUN_ID-F"
  sql custody "ALTER TABLE custody_event DISABLE TRIGGER custody_event_no_update_delete;
               UPDATE custody_event SET actor_id='mallory' WHERE order_id='$HAPPY_ORDER' AND seq=2;
               ALTER TABLE custody_event ENABLE TRIGGER custody_event_no_update_delete;" >/dev/null
  api GET "$CUSTODY_URL/custody/orders/$HAPPY_ORDER/verify" "$AUDITOR" "$T"
  check "verify reports INVALID" eq "$(printf '%s' "$BODY" | js 'd["valid"]')" "False"
  check "first broken link is #2" eq "$(printf '%s' "$BODY" | js 'd["brokenAtSeq"]')" "2"
  check "the append-only trigger is back on" eq "$(sql custody "SELECT tgenabled FROM pg_trigger WHERE tgname='custody_event_no_update_delete'")" "O"
}

scenario_I() {
  step "I. Avro schema evolution v1/v2 on the live broker"
  skip "I. not executable: producers still emit RobotTelemetry v1 and dispatch's codec registers v1 only; v1->v2 compatibility is covered by contracts' schema tests (see the final report)"
}

# ----------------------------------------------------------------------------------------------------------
login_all
[ "${#NURSE}" -gt 100 ] || { echo "Cannot log in on identity-service: is the stack up?"; exit 2; }
selected=${*:-happy A B E D CG H F I}
for s in $selected; do "scenario_$s"; done

printf '\n%s passed, %s failed, %s skipped (run %s)\n' "$passed" "$failed" "$skipped" "$RUN_ID"
[ "$failed" -eq 0 ]
