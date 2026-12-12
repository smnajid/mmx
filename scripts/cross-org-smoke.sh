#!/usr/bin/env bash
# cross-org-smoke.sh — End-to-end order-flow check over the local cross-org topology:
#
#   CGD@CGEG (http://localhost:8082, role=client)  →  LOC@LODH (http://localhost:8080, role=hub)
#
# Exercises, in order:
#   1. hub reference data (currency, institution + LOC counterparty accounts, delegated grant for CGD) on LODH
#   2. client onboarding on CGEG: the ClientRepresentative reads the LODH grant live, onboards the granted
#      institution with CGD counterparty accounts and switches on the routed tenor (client enablement)
#   3. PM order creation on CGEG through the order-creation (completion) API — currency, tenor and the
#      counterparty with its rate all come live from LODH — then intake → Leg A accept → client-side ROUTED,
#      hub-side order on LODH desk
#   4. hub trader assigns + executes the hub-side order
#   5. Leg B: CGEG client-side order converges to EXECUTED (RoutingOutcomeV1 via Kafka outbox)
#
# Prerequisites: ./mmx-cross-org-start.sh (or equivalent) running — both deployments healthy,
# identity stub on :8090, Redpanda up. Safe to re-run (idempotent reference data, unique refs).
#
# Environment:
#   LODH_URL   (default http://localhost:8080)
#   CGEG_URL   (default http://localhost:8082)
#   USER_ID    (default demo-trader)
#   CROSS_ORG_KEY (default local-dev-cgeg-key — CGEG's transport credential, see application-cgeg.yml)
#   INSTITUTION_CODE (default: an active LODH institution holding a EUR/3M Term rate)

set -euo pipefail

LODH_URL="${LODH_URL:-http://localhost:8080}"
CGEG_URL="${CGEG_URL:-http://localhost:8082}"
USER_ID="${USER_ID:-demo-trader}"
CROSS_ORG_KEY="${CROSS_ORG_KEY:-local-dev-cgeg-key}"
RUN_ID="$(date +%s)"

CURRENCY="EUR"
INSTITUTION_CODE="${INSTITUTION_CODE:-}"   # resolved from LODH's EUR/3M Term rates when unset
TENOR="3M"
CLIENT_PORTFOLIO="CGD-PM-${RUN_ID}"
EXTERNAL_REF="CGEG-SMOKE-${RUN_ID}"
EXECUTED_RATE="3.55"
AMOUNT="$((1000000 + (RUN_ID % 900) * 1000))"   # unique per run: identifies this run's hub-side order

GREEN='\033[0;32m'
RED='\033[0;31m'
NC='\033[0m'
ok()   { echo -e "${GREEN}[smoke]${NC} $*"; }
fail() { echo -e "${RED}[smoke] FAIL:${NC} $*" >&2; exit 1; }

json() { python3 -c "import json,sys; d=json.load(sys.stdin); print(eval(sys.argv[1]))" "$1" 2>/dev/null; }

value_date="$(python3 -c "from datetime import date, timedelta; print((date.today() + timedelta(days=2)).isoformat())")"

# ── 0. Health ─────────────────────────────────────────────────────────────────
curl -sf "${LODH_URL}/actuator/health" > /dev/null || fail "LODH not reachable at ${LODH_URL}"
curl -sf "${CGEG_URL}/actuator/health" > /dev/null || fail "CGEG not reachable at ${CGEG_URL}"
ok "both deployments healthy"

# Pin the hub session scope explicitly (demo-trader holds several scopes; the implicit default
# is resolved-order dependent — e.g. CGD sorts before LOC once V26 seeds the client scope).
curl -sf -X POST "${LODH_URL}/api/v1/session/scope" \
  -H "Content-Type: application/json" -H "X-User-Id: ${USER_ID}" \
  -d '{"legalEntityCode":"LOC","role":"TRADER"}' > /dev/null \
  || fail "could not re-scope ${USER_ID} to LOC/TRADER on LODH"

# ── 1. Hub reference data on LODH (idempotent) ────────────────────────────────
if curl -sf -H "X-User-Id: ${USER_ID}" "${LODH_URL}/api/v1/settings/currencies" | grep -q "\"${CURRENCY}\""; then
  ok "currency ${CURRENCY} already managed on LODH"
else
  curl -sf -X POST "${LODH_URL}/api/v1/settings/currencies" \
    -H "Content-Type: application/json" -H "X-User-Id: ${USER_ID}" \
    -d "{\"code\":\"${CURRENCY}\",\"minSubscriptionAmount\":100000,\"minIncreaseDecreaseAmount\":10000,\"enabledTenors\":[\"1W\",\"1M\",\"3M\",\"6M\"],\"enabledNoticePeriods\":[\"24H\",\"48H\"]}" \
    > /dev/null || fail "could not onboard currency ${CURRENCY} on LODH"
  ok "onboarded currency ${CURRENCY} on LODH"
fi

# Ensure the tenor we route with is enabled on the hub's managed currency.
CUR_TENORS="$(curl -sf -H "X-User-Id: ${USER_ID}" "${LODH_URL}/api/v1/settings/currencies/${CURRENCY}" \
  | python3 -c "import json,sys; print(' '.join(json.load(sys.stdin).get('enabledTenors') or []))")"
if [[ " ${CUR_TENORS} " != *" ${TENOR} "* ]]; then
  PATCH_FILE="$(mktemp)"
  curl -sf -X PATCH "${LODH_URL}/api/v1/settings/currencies/${CURRENCY}" \
    -H "Content-Type: application/json" -H "X-User-Id: ${USER_ID}" \
    -d "{\"enabledTenors\":[\"1W\",\"1M\",\"3M\",\"6M\"]}" \
    > "${PATCH_FILE}" || fail "could not enable ${TENOR} on managed currency ${CURRENCY}: $(cat "${PATCH_FILE}")"
  ok "enabled tenor ${TENOR} on managed currency ${CURRENCY}"
fi

# Resolve a hub institution LODH prices for EUR/3M: the client's order-creation options only offer
# institutions with a hub rate. The cross-org latest-rate read is grant-scoped (empty before the CGD
# grant exists), so read LODH's own Trader-scoped Term rates (Settings → Term rates), newest day first.
if [[ -z "${INSTITUTION_CODE}" ]]; then
  DAYS_JSON="$(curl -sf -H "X-User-Id: ${USER_ID}" "${LODH_URL}/api/v1/settings/term-rates/days")" \
    || fail "could not read LODH's Term rate trading days"
  for DAY in $(python3 -c "
import json, sys
print(' '.join(d['tradingDate'] for d in json.loads(sys.argv[1])))" "${DAYS_JSON}"); do
    RATES_JSON="$(curl -sf -H "X-User-Id: ${USER_ID}" "${LODH_URL}/api/v1/settings/term-rates?tradingDate=${DAY}")" \
      || fail "could not read LODH's Term rates for ${DAY}"
    INSTITUTION_CODE="$(python3 -c "
import json, sys
codes = sorted(r['institutionCode'] for r in json.loads(sys.argv[1])
               if r['currency'] == sys.argv[2] and r['tenor'] == sys.argv[3])
print(codes[0] if codes else '')
" "${RATES_JSON}" "${CURRENCY}" "${TENOR}")"
    if [[ -n "${INSTITUTION_CODE}" ]]; then break; fi
  done
  [[ -n "${INSTITUTION_CODE}" ]] \
    || fail "LODH holds no ${CURRENCY}/${TENOR} Term rate on an active institution — upload one (Settings → Term rates) or set INSTITUTION_CODE"
fi
[[ -n "${INSTITUTION_CODE}" ]] || fail "could not resolve a hub institution on LODH"
ok "hub institution for the flow: ${INSTITUTION_CODE}"

# Grant state for (institution, CGD, currency): absent / inactive / active; and whether it grants TENOR.
read -r GRANT_STATE GRANT_HAS_TENOR GRANT_TENORS_WITH_TENOR <<< "$(curl -sf -H "X-User-Id: ${USER_ID}" "${LODH_URL}/api/v1/settings/delegated-grants" | python3 -c "
import json, sys
rows = [r for r in json.load(sys.stdin)
        if r.get('hubInstitutionCode') == sys.argv[1] and r.get('clientLegalEntityCode') == 'CGD'
        and r.get('currency') == sys.argv[2]]
r = rows[0] if rows else None
state = 'absent' if r is None else ('active' if r.get('active') else 'inactive')
tenors = (r or {}).get('enabledTenors') or []
print(state, str(sys.argv[3] in tenors).lower(), json.dumps(sorted(set(tenors) | {sys.argv[3]}), separators=(',', ':')))
" "${INSTITUTION_CODE}" "${CURRENCY}" "${TENOR}")"
GRANT_PATH="${LODH_URL}/api/v1/settings/delegated-grants/${INSTITUTION_CODE}/CGD/${CURRENCY}"
GRANT_FILE="$(mktemp)"
if [[ "${GRANT_STATE}" == "absent" ]]; then
  curl -sf -X POST "${LODH_URL}/api/v1/settings/delegated-grants" \
    -H "Content-Type: application/json" -H "X-User-Id: ${USER_ID}" \
    -d "{\"hubInstitutionCode\":\"${INSTITUTION_CODE}\",\"clientLegalEntityCode\":\"CGD\",\"currency\":\"${CURRENCY}\",\"enabledTenors\":[\"${TENOR}\"],\"enabledNoticePeriods\":[]}" \
    > "${GRANT_FILE}" || fail "could not create delegated grant on LODH: $(cat "${GRANT_FILE}")"
  ok "created delegated grant ${INSTITUTION_CODE}→CGD/${CURRENCY} (tenors: ${TENOR}) on LODH"
else
  if [[ "${GRANT_STATE}" == "inactive" ]]; then
    curl -sf -X POST "${GRANT_PATH}/reactivate" -H "X-User-Id: ${USER_ID}" > "${GRANT_FILE}" \
      || fail "could not reactivate delegated grant on LODH: $(cat "${GRANT_FILE}")"
    ok "reactivated delegated grant ${INSTITUTION_CODE}→CGD/${CURRENCY} on LODH"
  else
    ok "delegated grant ${INSTITUTION_CODE}→CGD/${CURRENCY} already active on LODH"
  fi
  if [[ "${GRANT_HAS_TENOR}" != "true" ]]; then
    # Client enablement can only switch on granted tenors; add the routed tenor, keeping the others.
    curl -sf -X PATCH "${GRANT_PATH}" \
      -H "Content-Type: application/json" -H "X-User-Id: ${USER_ID}" \
      -d "{\"enabledTenors\":${GRANT_TENORS_WITH_TENOR}}" > "${GRANT_FILE}" \
      || fail "could not grant ${TENOR} on ${INSTITUTION_CODE}→CGD/${CURRENCY}: $(cat "${GRANT_FILE}")"
    ok "granted tenor ${TENOR} on ${INSTITUTION_CODE}→CGD/${CURRENCY}"
  fi
fi

# LOC's own counterparty accounts: the hub refuses a routed order at Leg A without them.
ACCT_FILE="$(mktemp)"
curl -sf -X PUT "${LODH_URL}/api/v1/settings/institutions/${INSTITUTION_CODE}/counterparty-accounts" \
  -H "Content-Type: application/json" -H "X-User-Id: ${USER_ID}" \
  -d "{\"termCounterpartyAccount\":\"LOC-${INSTITUTION_CODE}-T\",\"onCallCounterpartyAccount\":\"LOC-${INSTITUTION_CODE}-OC\"}" \
  > "${ACCT_FILE}" || fail "could not set LOC counterparty accounts on ${INSTITUTION_CODE}: $(cat "${ACCT_FILE}")"
ok "LOC counterparty accounts set on ${INSTITUTION_CODE}"

# ── 2. Client onboarding on CGEG ──────────────────────────────────────────────
curl -sf -X POST "${CGEG_URL}/api/v1/session/scope" \
  -H "Content-Type: application/json" -H "X-User-Id: ${USER_ID}" \
  -d '{"legalEntityCode":"CGD","role":"CLIENT_REPRESENTATIVE"}' > /dev/null \
  || fail "could not re-scope ${USER_ID} to CGD/CLIENT_REPRESENTATIVE on CGEG"
GRANTS="$(curl -sf -H "X-User-Id: ${USER_ID}" "${CGEG_URL}/api/v1/settings/delegated-grants/client")"
echo "${GRANTS}" | grep -q "\"${INSTITUTION_CODE}\"" \
  || fail "CGEG remote grant read returned no ${INSTITUTION_CODE} grant: ${GRANTS}"
ok "CGEG reads the LODH grant live — ${INSTITUTION_CODE} is a granted institution for CGD"

# Onboard (or re-onboard) the granted institution at CGD, with CGD's own counterparty accounts.
GRANTED="$(curl -sf -H "X-User-Id: ${USER_ID}" "${CGEG_URL}/api/v1/settings/institutions/granted")" \
  || fail "CGEG granted-institution list failed"
read -r CLIENT_INSTITUTION_CODE CLIENT_CLOSED <<< "$(python3 -c "
import json, sys
rows = [r for r in json.loads(sys.argv[1]) if r.get('hubInstitutionCode') == sys.argv[2]]
r = rows[0] if rows else {}
print(r.get('onboardedInstitutionCode') or '-', str(r.get('closedToNewBusiness', False)).lower())
" "${GRANTED}" "${INSTITUTION_CODE}")"
CGD_ACCOUNTS="\"termCounterpartyAccount\":\"CGD-${INSTITUTION_CODE}-T\",\"onCallCounterpartyAccount\":\"CGD-${INSTITUTION_CODE}-OC\""
ONBOARD_FILE="$(mktemp)"
if [[ "${CLIENT_INSTITUTION_CODE}" == "-" || "${CLIENT_CLOSED}" == "true" ]]; then
  # Creates the onboarded institution (201), or reopens an offboarded one (200).
  curl -sf -X POST "${CGEG_URL}/api/v1/settings/institutions" \
    -H "Content-Type: application/json" -H "X-User-Id: ${USER_ID}" \
    -d "{\"hubInstitutionCode\":\"${INSTITUTION_CODE}\",${CGD_ACCOUNTS}}" > "${ONBOARD_FILE}" \
    || fail "could not onboard ${INSTITUTION_CODE} at CGD: $(cat "${ONBOARD_FILE}")"
  CLIENT_INSTITUTION_CODE="$(json "d['institutionCode']" < "${ONBOARD_FILE}")"
  ok "onboarded ${INSTITUTION_CODE} at CGD as ${CLIENT_INSTITUTION_CODE} ($(json "d['displayName']" < "${ONBOARD_FILE}"))"
fi
curl -sf -X PUT "${CGEG_URL}/api/v1/settings/institutions/${CLIENT_INSTITUTION_CODE}/counterparty-accounts" \
  -H "Content-Type: application/json" -H "X-User-Id: ${USER_ID}" \
  -d "{${CGD_ACCOUNTS}}" > "${ONBOARD_FILE}" \
  || fail "could not set CGD counterparty accounts on ${CLIENT_INSTITUTION_CODE}: $(cat "${ONBOARD_FILE}")"
ok "CGD counterparty accounts set on ${CLIENT_INSTITUTION_CODE}"

# Client enablement is opt-in: switch on the routed tenor for the currency.
ENABLE_FILE="$(mktemp)"
curl -sf -X PUT "${CGEG_URL}/api/v1/settings/institutions/${CLIENT_INSTITUTION_CODE}/enablement/${CURRENCY}" \
  -H "Content-Type: application/json" -H "X-User-Id: ${USER_ID}" \
  -d "{\"enabledTenors\":[\"${TENOR}\"],\"enabledNoticePeriods\":[]}" > "${ENABLE_FILE}" \
  || fail "could not enable ${CURRENCY}/${TENOR} on ${CLIENT_INSTITUTION_CODE}: $(cat "${ENABLE_FILE}")"
ok "client enablement ${CURRENCY}/${TENOR} switched on for ${CLIENT_INSTITUTION_CODE}"

# ── 3. PM order creation on CGEG: options come live from LODH ───────────────
OC="${CGEG_URL}/api/v1/order-creation/term"
curl -sf -H "X-User-Id: ${USER_ID}" "${OC}/currencies?legalEntityCode=CGD" | python3 -c "
import json, sys; sys.exit(0 if sys.argv[1] in json.load(sys.stdin)['currencies'] else 1)" "${CURRENCY}" \
  || fail "CGEG order-creation currencies do not offer ${CURRENCY} (hub rates not read from LODH?)"
curl -sf -H "X-User-Id: ${USER_ID}" "${OC}/tenors?legalEntityCode=CGD&currency=${CURRENCY}" | python3 -c "
import json, sys; sys.exit(0 if sys.argv[1] in json.load(sys.stdin)['tenors'] else 1)" "${TENOR}" \
  || fail "CGEG order-creation tenors for ${CURRENCY} do not offer ${TENOR}"
COUNTERPARTIES="$(curl -sf -H "X-User-Id: ${USER_ID}" \
  "${OC}/counterparties?legalEntityCode=CGD&currency=${CURRENCY}&tenor=${TENOR}")" \
  || fail "CGEG order-creation counterparties failed"
OFFERED_RATE="$(python3 -c "
import json, sys
rows = [r for r in json.loads(sys.argv[1])['counterparties'] if r['institutionCode'] == sys.argv[2]]
print(rows[0]['rate'] if rows else '')
" "${COUNTERPARTIES}" "${CLIENT_INSTITUTION_CODE}")"
[[ -n "${OFFERED_RATE}" ]] \
  || fail "CGEG does not offer ${CLIENT_INSTITUTION_CODE} for ${CURRENCY}/${TENOR}: ${COUNTERPARTIES}"
ok "CGEG order-creation API offers ${CURRENCY}/${TENOR} on ${CLIENT_INSTITUTION_CODE} at ${OFFERED_RATE}% (rate read live from LODH)"

# ── 4. PM intake on CGEG → Leg A ─────────────────────────────────────────────
INTAKE_BODY_FILE="$(mktemp)"
HTTP_CODE="$(curl -sS -o "${INTAKE_BODY_FILE}" -w "%{http_code}" -X POST "${CGEG_URL}/api/v1/orders" \
  -H "Content-Type: application/json" \
  -d "{
        \"externalOrderReference\":\"${EXTERNAL_REF}\",
        \"legalEntityCode\":\"CGD\",
        \"orderType\":\"TERM\",
        \"orderOperation\":\"SUBSCRIPTION\",
        \"portfolioNumber\":\"${CLIENT_PORTFOLIO}\",
        \"currency\":\"${CURRENCY}\",
        \"amount\":${AMOUNT},
        \"valueDate\":\"${value_date}\",
        \"institutionCode\":\"${CLIENT_INSTITUTION_CODE}\",
        \"tenor\":\"${TENOR}\"
      }")"
[[ "${HTTP_CODE}" == "201" || "${HTTP_CODE}" == "200" ]] || fail "CGEG intake → HTTP ${HTTP_CODE}: $(cat "${INTAKE_BODY_FILE}")"
CLIENT_ORDER_ID="$(json "d['orderId']" < "${INTAKE_BODY_FILE}")"
CLIENT_STATUS="$(json "d['status']" < "${INTAKE_BODY_FILE}")"
[[ "${CLIENT_STATUS}" == "ROUTED" ]] || fail "expected client-side ROUTED after Leg A accept, got ${CLIENT_STATUS}: $(cat "${INTAKE_BODY_FILE}")"
ok "CGEG intake ${EXTERNAL_REF} → client-side order ${CLIENT_ORDER_ID} is ROUTED (Leg A accepted by LODH)"

# ── 5. Hub-side order on the LODH desk ───────────────────────────────────────
DESK_FILE="$(mktemp)"
curl -sf -H "X-User-Id: ${USER_ID}" "${LODH_URL}/api/v1/orders/term/received?receivedView=ALL&size=100" > "${DESK_FILE}"
# Order summaries carry no routing correlation field: this run's hub-side order is the routed CGD order
# (hub portfolio CGD-LOC-*) with this run's unique amount and value date.
HUB_ORDER_ID="$(python3 - "${DESK_FILE}" "${AMOUNT}" "${value_date}" <<'PY'
import json, sys
rows = json.load(open(sys.argv[1]))
items = rows.get("items") or rows.get("content") or rows
match = [r for r in items
         if r.get("portfolioNumber", "").startswith("CGD-LOC")
         and float(r.get("amount", 0)) == float(sys.argv[2])
         and r.get("valueDate") == sys.argv[3]]
print(match[0]["orderId"] if match else "")
PY
)"
[[ -n "${HUB_ORDER_ID}" ]] || fail "no hub-side order found on LODH desk for ${EXTERNAL_REF}: $(head -c 400 "${DESK_FILE}")"
ok "hub-side order ${HUB_ORDER_ID} on LODH desk (Received)"

curl -sf -X POST "${LODH_URL}/api/v1/orders/${HUB_ORDER_ID}/assign" -H "X-User-Id: ${USER_ID}" > /dev/null \
  || fail "assign failed on LODH for ${HUB_ORDER_ID}"
EXEC_FILE="$(mktemp)"
HTTP_CODE="$(curl -sS -o "${EXEC_FILE}" -w "%{http_code}" -X POST "${LODH_URL}/api/v1/orders/${HUB_ORDER_ID}/execute" \
  -H "Content-Type: application/json" -H "X-User-Id: ${USER_ID}" \
  -d "{\"executedRate\":${EXECUTED_RATE}}")"
[[ "${HTTP_CODE}" == "200" ]] || fail "execute failed on LODH (HTTP ${HTTP_CODE}): $(cat "${EXEC_FILE}")"
ok "LODH trader assigned + executed hub-side order ${HUB_ORDER_ID} (rate ${EXECUTED_RATE}%)"

# ── 6. Leg B: CGEG client-side converges to EXECUTED ─────────────────────────
echo -n "[smoke] polling CGEG for Leg-B EXECUTED outcome"
for _ in $(seq 1 20); do
  DETAIL_FILE="$(mktemp)"
  curl -sf -H "X-User-Id: ${USER_ID}" "${CGEG_URL}/api/v1/orders/${CLIENT_ORDER_ID}" > "${DETAIL_FILE}" || { sleep 2; continue; }
  STATUS="$(json "d['status']" < "${DETAIL_FILE}")"
  if [[ "${STATUS}" == "EXECUTED" ]]; then
    echo ""
    ok "client-side order ${CLIENT_ORDER_ID} is EXECUTED on CGEG (Leg B outcome applied)"
    ok "order flow CGD@CGEG → LOC@LODH verified end-to-end"
    exit 0
  fi
  echo -n "."
  sleep 2
done
echo ""
fail "client-side order ${CLIENT_ORDER_ID} did not reach EXECUTED within 40s — check Leg-B topic mmx.routed-order-outcome.LODH"
