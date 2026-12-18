#!/usr/bin/env bash
# Smoke test for an already running local stack (`docker compose up -d --wait`): pays with one
# card per bank simulator outcome, then reads each payment back through its Location.
# It never starts, stops or deletes containers or volumes.
#
# Prerequisites: bash, curl, jq, od, and the gateway reachable from this machine.
# Usage: scripts/smoke-test.sh
#   GATEWAY_URL        default http://localhost:8090
#   MERCHANT_ID        default merchant-a
#   MERCHANT_PASSWORD  default the compose demo password
set -euo pipefail

gateway_url=${GATEWAY_URL:-http://localhost:8090}
gateway_url=${gateway_url%/}
merchant_id=${MERCHANT_ID:-merchant-a}
merchant_password=${MERCHANT_PASSWORD:-merchant-a-demo-password}
payments_path=/api/v1/payments

fail() {
  printf 'FAIL %s\n' "$*" >&2
  exit 1
}

for tool in curl jq od; do
  command -v "$tool" >/dev/null || fail "missing prerequisite: $tool"
done

expiry_year=$(($(date +%Y) + 2))
run_id=$(od -An -N8 -tx1 /dev/urandom | tr -d ' \n')
work_dir=$(mktemp -d)
trap 'rm -rf "$work_dir"' EXIT

# Credentials reach curl through a config on a pipe: never in argv (visible in ps) or in output.
curl_config() {
  local user="$merchant_id:$merchant_password"
  user=${user//\\/\\\\}
  user=${user//\"/\\\"}
  printf 'user = "%s"\n' "$user"
}

# request LABEL METHOD URL [IDEMPOTENCY_KEY]: POST sends $work_dir/request; prints the HTTP status.
request() {
  local label=$1 method=$2 url=$3 key=${4:-}
  local args=(--silent --max-time 10 --request "$method"
    --output "$work_dir/body" --dump-header "$work_dir/headers" --write-out '%{http_code}')
  if [[ $method == POST ]]; then
    args+=(--header 'Content-Type: application/json' --header "Idempotency-Key: $key"
      --data-binary "@$work_dir/request")
  fi
  # -q must come first: it stops ~/.curlrc from adding options such as verbose or location-trusted.
  curl -q "${args[@]}" --config <(curl_config) "$url" ||
    fail "$label: cannot reach the gateway at $gateway_url (curl exit $?)"
}

problem_title() {
  jq -r '" (" + (.title // "no title") + ")"' "$work_dir/body" 2>/dev/null || true
}

# assert_payment LABEL CARD STATUS REASON: checks $work_dir/body, never printing the card number.
assert_payment() {
  local label=$1 card=$2 status=$3 reason=$4
  if grep -q "$card" "$work_dir/body" || jq -e 'has("card_number") or has("cvv")' \
    "$work_dir/body" >/dev/null; then
    fail "$label: response exposes the card number or CVV"
  fi
  jq -e --arg status "$status" --arg reason "$reason" --arg last_four "${card: -4}" '
    .status == $status and (.decline_reason // "") == $reason
      and .card_number_last_four == $last_four' "$work_dir/body" >/dev/null ||
    fail "$label: expected $status ${reason:-without reason}, got $(actual_payment)"
}

actual_payment() {
  jq -c '{status, decline_reason, card_number_last_four}' "$work_dir/body" 2>/dev/null ||
    echo 'no JSON'
}

check_card() {
  local label=$1 card=$2 status=$3 reason=$4 http_status id location
  jq -n --arg card "$card" --argjson year "$expiry_year" \
    '{card_number: $card, expiry_month: 1, expiry_year: $year, currency: "GBP", amount: 1050,
      cvv: "123"}' >"$work_dir/request"

  http_status=$(request "$label" POST "$gateway_url$payments_path" "smoke-$run_id-$label")
  [[ $http_status == 201 ]] || fail "$label: POST returned HTTP $http_status$(problem_title)"
  assert_payment "$label" "$card" "$status" "$reason"
  id=$(jq -r .id "$work_dir/body")

  # Only a Location naming this payment on this gateway is followed: credentials go nowhere else.
  location=$(sed -n 's/^[Ll]ocation: *//p' "$work_dir/headers" | tr -d '\r')
  case $location in
    "$payments_path/$id" | "$gateway_url$payments_path/$id") ;;
    *) fail "$label: Location does not name payment $id on the gateway; not followed" ;;
  esac

  http_status=$(request "$label" GET "$gateway_url$payments_path/$id")
  [[ $http_status == 200 ]] ||
    fail "$label: GET Location returned HTTP $http_status$(problem_title)"
  [[ $(jq -r .id "$work_dir/body") == "$id" ]] || fail "$label: GET returned a different payment"
  assert_payment "$label" "$card" "$status" "$reason"

  printf 'ok   %-11s card ending %s -> %s%s\n' \
    "$label" "${card: -4}" "$status" "${reason:+ $reason}"
}

check_card authorized 2222405343248877 Authorized ""
check_card declined 2222405343248878 Declined issuer_declined
check_card unavailable 2222405343248870 Declined bank_unavailable
printf 'smoke test passed against %s\n' "$gateway_url"
