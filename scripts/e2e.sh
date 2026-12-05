#!/usr/bin/env bash
# End-to-end check of a running deployment, through its public entry point only:
# a new shopper signs up, browses, checks out, pays cash on delivery, and
# cancels a second order - across all four services, the gateway and the outbox.
#
#   scripts/e2e.sh                       # http://localhost
#   scripts/e2e.sh https://shop.example  # any deployment
#
# Exits non-zero at the first step that does not behave. Creates one account and
# two orders each run; it changes nothing else.
set -euo pipefail

BASE="${1:-http://localhost}"
PY="$(command -v python3 || command -v python)"
PASS=0

fail() { echo "FAIL: $*" >&2; exit 1; }
ok() { PASS=$((PASS + 1)); echo "  ok  $*"; }
json() { "$PY" -c "import sys,json; d=json.load(sys.stdin); print(eval(sys.argv[1]))" "$1"; }
STATUS_FILE="$(mktemp)"; trap 'rm -f "$STATUS_FILE"' EXIT
call() { # method path [body] -> response body on stdout; status via $(status)
  local method="$1" path="$2" body="${3:-}"
  local args=(-s -o - -w '\n%{http_code}' -X "$method" "$BASE$path" -H 'Content-Type: application/json')
  [[ -n "${TOKEN:-}" ]] && args+=(-H "Authorization: Bearer $TOKEN")
  [[ -n "$body" ]] && args+=(--data "$body")
  local out; out="$(curl "${args[@]}")"
  # Written to a file, not a variable: call usually runs inside $(...), a subshell.
  echo "${out##*$'\n'}" > "$STATUS_FILE"
  echo "${out%$'\n'*}"
}
status() { cat "$STATUS_FILE"; }
expect() { [[ "$(status)" == "$1" ]] || fail "$2 (expected HTTP $1, got $(status))"; }
eventually() { # description, command that must print "yes", within 20 seconds
  for _ in $(seq 1 40); do [[ "$(eval "$2")" == "yes" ]] && { ok "$1"; return; }; sleep 0.5; done
  fail "$1 (not within 20s)"
}

echo "ShopKart end-to-end against $BASE"
TOKEN=""

# --- anonymous ---------------------------------------------------------------
call GET /api/storefront/home > /dev/null; expect 200 "storefront home"; ok "storefront home is public"
results="$(call GET '/api/products/search?q=apples&size=5')"; expect 200 "catalogue search"
PRODUCT="$(json "[p['id'] for p in d['data']['items'] if p.get('quantity', 0) > 5][0]" <<<"$results")"
ok "search finds product $PRODUCT"
call GET /api/cart > /dev/null; expect 401 "cart without a token"; ok "cart needs sign-in"
call GET '/internal/users?ids=1' > /dev/null; expect 404 "internal path"; ok "internal API is not exposed"

# --- sign up -------------------------------------------------------------------
USERNAME="e2e$(date +%s)$RANDOM"
signup="$(call POST /api/auth/register "{\"username\":\"$USERNAME\",\"email\":\"$USERNAME@example.com\",\"password\":\"correct-horse-1\"}")"
expect 200 "register"
TOKEN="$(json "d['data']['accessToken']" <<<"$signup")"
REFRESH="$(json "d['data']['refreshToken']" <<<"$signup")"
ok "registered $USERNAME"
refreshed="$(TOKEN="" call POST /api/auth/refresh "{\"refreshToken\":\"$REFRESH\"}")"; expect 200 "refresh"
TOKEN="$(json "d['data']['accessToken']" <<<"$refreshed")"
ok "refresh token rotates"

address="$(call POST /api/addresses '{"fullName":"E2E Shopper","phone":"9876543210","line1":"1 Test Street","city":"Bengaluru","state":"Karnataka","pincode":"560001"}')"
expect 201 "address"
ADDRESS="$(json "d['data']['id']" <<<"$address")"
ok "address $ADDRESS saved"

stock() { call GET "/api/products/$PRODUCT" | json "d['data']['quantity']"; }
BEFORE="$(stock)"

# --- checkout and pay ----------------------------------------------------------
call POST /api/cart/items "{\"productId\":$PRODUCT,\"quantity\":2}" > /dev/null; expect 201 "add to cart"
cart="$(call GET /api/cart)"; expect 200 "cart"
[[ "$(json "len(d['data']['items'])" <<<"$cart")" == "1" ]] || fail "cart should hold one line"
ok "cart priced live: $(json "d['data']['total']" <<<"$cart")"

order="$(call POST /api/cart/checkout "{\"addressId\":$ADDRESS}")"; expect 201 "checkout"
ORDER="$(json "d['data']['id']" <<<"$order")"
[[ "$(json "d['data']['status']" <<<"$order")" == "CREATED" ]] || fail "checked-out order should be CREATED"
[[ "$(json "d['data']['customerUsername']" <<<"$order")" == "$USERNAME" ]] || fail "order should name its customer"
ok "order $ORDER created"
[[ "$(stock)" == "$((BEFORE - 2))" ]] || fail "stock should drop by 2 (was $BEFORE, now $(stock))"
ok "stock reserved: $BEFORE -> $((BEFORE - 2))"

payment="$(call POST /api/payments "{\"orderId\":$ORDER,\"method\":\"COD\"}")"; expect 201 "payment"
# Cash on delivery is not paid until the courier collects it: the payment waits
# as PENDING and the order stays CREATED (it may ship, but it is not PAID).
[[ "$(json "d['data']['status']" <<<"$payment")" == "PENDING" ]] || fail "a COD payment should be PENDING"
ok "cash on delivery recorded as pending"
sleep 3
[[ "$(call GET /api/orders/$ORDER | json "d['data']['status']")" == "CREATED" ]] \
  || fail "a COD order should stay CREATED until delivered"
ok "COD order $ORDER is not marked paid before delivery"

# The rest of the cash-on-delivery life needs the admin, which exists only when
# the deployment set SEED_ADMIN_PASSWORD. Pass the same value as E2E_ADMIN_PASSWORD.
if [[ -n "${E2E_ADMIN_PASSWORD:-}" ]]; then
  SHOPPER_TOKEN="$TOKEN"; TOKEN=""
  admin="$(call POST /api/auth/login "{\"username\":\"admin\",\"password\":\"$E2E_ADMIN_PASSWORD\"}")"
  expect 200 "admin sign-in"
  TOKEN="$(json "d['data']['accessToken']" <<<"$admin")"
  call PATCH "/api/orders/$ORDER/status?status=SHIPPED" > /dev/null; expect 200 "ship the COD order"
  call PATCH "/api/orders/$ORDER/status?status=DELIVERED" > /dev/null; expect 200 "deliver it"
  ok "COD order shipped unpaid and delivered"
  TOKEN="$SHOPPER_TOKEN"
  eventually "delivery recorded the cash as collected through the outbox" \
    "[[ \$(call GET /api/payments/order/$ORDER | json \"d['data']['status']\") == SUCCESS ]] && echo yes"
else
  echo "  --  skipped the delivery leg (set E2E_ADMIN_PASSWORD to run it)"
fi

# --- a second order, cancelled -----------------------------------------------
second="$(call POST /api/orders "{\"items\":[{\"productId\":$PRODUCT,\"quantity\":1}]}")"; expect 201 "direct order"
SECOND="$(json "d['data']['id']" <<<"$second")"
call POST "/api/orders/$SECOND/cancel" > /dev/null; expect 200 "cancel"
eventually "cancelled order's stock returned through the outbox" \
  "[[ \$(stock) == $((BEFORE - 2)) ]] && echo yes"

call POST /api/orders "{\"items\":[{\"productId\":$PRODUCT,\"quantity\":100000000}]}" > /dev/null
expect 409 "over-buying"; ok "over-buying is refused"

echo "All $PASS checks passed."
