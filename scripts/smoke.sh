#!/usr/bin/env bash
# Checks a running service end to end: ./scripts/smoke.sh [base-url]
set -euo pipefail

BASE="${1:-${BASE_URL:-http://localhost:8080}}"
BODY="$(mktemp)"
trap 'rm -f "$BODY"' EXIT

fail() { echo "FAIL: $*" >&2; [ -s "$BODY" ] && cat "$BODY" >&2; exit 1; }
uuid() { uuidgen | tr '[:upper:]' '[:lower:]'; }

# request METHOD PATH [IDEMPOTENCY_KEY] [JSON] -> prints HTTP status, body goes to $BODY
request() {
  local args=(-s -o "$BODY" -w '%{http_code}' -X "$1" "$BASE$2" -H 'Content-Type: application/json')
  [ -n "${3:-}" ] && args+=(-H "Idempotency-Key: $3")
  [ -n "${4:-}" ] && args+=(-d "$4")
  curl "${args[@]}"
}

expect() { [ "$1" = "$2" ] || fail "$3: expected HTTP $2, got $1"; }
expect_balance() {
  request GET "/api/v1/wallets/$1" >/dev/null
  jq -e --argjson want "$2" '.balance == $want' "$BODY" >/dev/null || fail "wallet $1: expected balance $2"
}

for _ in $(seq 1 30); do
  curl -sf "$BASE/actuator/health/readiness" >/dev/null && break
  sleep 1
done
curl -sf "$BASE/actuator/health/readiness" | grep -q '"UP"' || fail "service is not ready at $BASE"

expect "$(request POST /api/v1/wallets)" 201 "create wallet A"; A="$(jq -r .id "$BODY")"
expect "$(request POST /api/v1/wallets)" 201 "create wallet B"; B="$(jq -r .id "$BODY")"

KEY="$(uuid)"
expect "$(request POST "/api/v1/wallets/$A/operations" "$KEY" '{"type":"DEPOSIT","amount":100.00}')" 201 "deposit"
expect "$(request POST "/api/v1/wallets/$A/operations" "$KEY" '{"type":"DEPOSIT","amount":100.00}')" 200 "deposit retry"
expect "$(request POST "/api/v1/wallets/$A/operations" "$(uuid)" '{"type":"WITHDRAW","amount":150.00}')" 409 "overdraw"
TRANSFER="$(jq -nc --arg from "$A" --arg to "$B" '{fromWalletId: $from, toWalletId: $to, amount: 40.00}')"
expect "$(request POST /api/v1/transfers "$(uuid)" "$TRANSFER")" 201 "transfer"

expect_balance "$A" 60
expect_balance "$B" 40

expect "$(request GET "/api/v1/wallets/$A/operations")" 200 "history"
[ "$(jq -r '[.items[].type] | join(",")' "$BODY")" = "TRANSFER_OUT,DEPOSIT" ] || fail "unexpected history"

# holds: reserve, partial capture, and expiry by the background job
expect "$(request POST "/api/v1/wallets/$A/holds" "$(uuid)" '{"amount":20.00}')" 201 "authorize"; HOLD="$(jq -r .id "$BODY")"
expect "$(request GET "/api/v1/wallets/$A")" 200 "wallet with hold"
jq -e '.held == 20 and .available == 40' "$BODY" >/dev/null || fail "hold is not reflected in the wallet"
expect "$(request POST "/api/v1/holds/$HOLD/capture" "" '{"amount":15.00}')" 200 "capture"
expect_balance "$A" 45

expect "$(request POST "/api/v1/wallets/$B/holds" "$(uuid)" '{"amount":10.00,"ttlSeconds":1}')" 201 "short hold"; SHORT="$(jq -r .id "$BODY")"
for _ in $(seq 1 15); do
  request GET "/api/v1/holds/$SHORT" >/dev/null
  [ "$(jq -r .status "$BODY")" = "EXPIRED" ] && break
  sleep 1
done
[ "$(jq -r .status "$BODY")" = "EXPIRED" ] || fail "hold did not expire"
expect "$(request GET "/api/v1/wallets/$B")" 200 "wallet after expiry"
jq -e '.held == 0 and .available == 40' "$BODY" >/dev/null || fail "expired hold was not released"

# hot wallet: deposits land in credit shards, a withdrawal folds them back into the balance
expect "$(request POST /api/v1/wallets "" '{"creditShards":4}')" 201 "create sharded wallet"; HOT="$(jq -r .id "$BODY")"
jq -e '.creditShards == 4' "$BODY" >/dev/null || fail "creditShards not returned"
for _ in 1 2 3; do
  expect "$(request POST "/api/v1/wallets/$HOT/operations" "$(uuid)" '{"type":"DEPOSIT","amount":10.00}')" 201 "sharded deposit"
done
expect_balance "$HOT" 30
expect "$(request POST "/api/v1/wallets/$HOT/operations" "$(uuid)" '{"type":"WITHDRAW","amount":25.00}')" 201 "withdraw from shards"
jq -e '.balanceAfter == 5' "$BODY" >/dev/null || fail "withdrawal did not fold shards"

# daily limit: withdrawals and holds count against it, deposits do not; the limit can be lifted
expect "$(request POST /api/v1/wallets "" '{"dailyLimit":50.00}')" 201 "create limited wallet"; LIM="$(jq -r .id "$BODY")"
expect "$(request POST "/api/v1/wallets/$LIM/operations" "$(uuid)" '{"type":"DEPOSIT","amount":100.00}')" 201 "deposit to limited"
expect "$(request POST "/api/v1/wallets/$LIM/operations" "$(uuid)" '{"type":"WITHDRAW","amount":30.00}')" 201 "withdraw within limit"
expect "$(request POST "/api/v1/wallets/$LIM/holds" "$(uuid)" '{"amount":15.00}')" 201 "hold within limit"
expect "$(request POST "/api/v1/wallets/$LIM/operations" "$(uuid)" '{"type":"WITHDRAW","amount":10.00}')" 409 "over the limit"
jq -e '.code == "daily-limit-exceeded"' "$BODY" >/dev/null || fail "wrong error code for the limit"
expect "$(request GET "/api/v1/wallets/$LIM")" 200 "limited wallet"
jq -e '.debitedToday == 45 and .dailyLimitRemaining == 5' "$BODY" >/dev/null || fail "limit usage is not reported"
expect "$(request PUT "/api/v1/wallets/$LIM/daily-limit" "" '{"dailyLimit":null}')" 200 "remove limit"
expect "$(request POST "/api/v1/wallets/$LIM/operations" "$(uuid)" '{"type":"WITHDRAW","amount":10.00}')" 201 "withdraw without limit"

curl -sf "$BASE/actuator/prometheus" | grep -q '^wallet_operations_total' || fail "metrics are missing"

# double-entry ledger: every balance above must agree with the sum of its postings
curl -sf "$BASE/actuator/reconciliation" -o "$BODY" || fail "reconciliation endpoint is not available"
jq -e '.mismatchCount == 0 and .ledgerTotal == 0 and .walletsChecked > 0' "$BODY" >/dev/null \
  || fail "balances disagree with the ledger"

echo "OK: smoke test passed against $BASE"
