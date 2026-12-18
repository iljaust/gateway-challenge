# Service overview

The payment gateway sits between merchants and an acquiring bank. A merchant sends a card
payment and gets an answer, and can later retrieve the payment by its ID. The gateway sends an
**authorization** to the bank, which places a hold on the card. Capture, refunds and settlement
are outside the exercise.

The [OpenAPI contract](openapi.yaml) defines the two routes, the validation rules and every
error body. The [diagrams](diagrams/) show the parts and flows, and the [ADRs](adr/) record the
main decisions.

## API

| Route                       | Purpose                                                         |
|-----------------------------|-----------------------------------------------------------------|
| `POST /api/v1/payments`     | Authorize a card payment. Requires an `Idempotency-Key` header. |
| `GET /api/v1/payments/{id}` | Retrieve one of the caller's own payments.                      |

Both routes need HTTP Basic credentials. The username is the merchant ID
([ADR 0005](adr/0005-local-http-basic-merchant-authentication.md)). A merchant sees only its
own payments: another merchant's payment ID returns 404, the same as an unknown ID.

A processed payment is `Authorized` or `Declined`. A declined payment carries a
`decline_reason` that tells the merchant whether a hold may exist
([ADR 0003](adr/0003-unknown-bank-outcomes-are-declined-with-a-reason.md)). A request that
fails validation gets **422 Rejected** and never reaches the bank.

| Response                             | When                                                                                             |
|--------------------------------------|--------------------------------------------------------------------------------------------------|
| 201 `Authorized`                     | The bank approved the hold.                                                                      |
| 201 `Declined`                       | The bank refused, was unavailable, or gave no usable answer.                                     |
| 201 with `Idempotent-Replayed: true` | A retry with the same key and body. The stored result is returned; the bank is not called again. |
| 400                                  | Malformed JSON or an invalid `Idempotency-Key`.                                                  |
| 401                                  | Missing or wrong credentials.                                                                    |
| 404                                  | No such payment for this merchant.                                                               |
| 406                                  | The `Accept` header names no type compatible with `application/json` (`q=0` is not a refusal).   |
| 409 with `Retry-After`               | The payment for this key is still in flight.                                                     |
| 422                                  | Invalid fields (`Rejected`), or a key reused for a different payment.                            |

Errors are [RFC 9457 Problem Details](https://www.rfc-editor.org/rfc/rfc9457) with a
`type` such as `/problems/payment-rejected`.

Amounts are positive integers in minor units (1050 is £10.50). Supported currencies are GBP,
EUR and USD. Cards are valid through the end of the expiry month in UTC. The gateway checks
digit count and format but skips Luhn, so the supplied simulator cards work.

## How a payment is processed

1. Spring Security authenticates the merchant.
2. The controller parses and validates the body, then checks the idempotency key. An invalid
   body is reported before an invalid key.
3. The service checks the card expiry, so an expired card with an invalid key gets the key's
   400. It then inserts a `PENDING` payment and commits it. The
   unique merchant and key pair decides whether this request is new or a retry
   ([ADR 0001](adr/0001-idempotency-through-a-committed-pending-reservation.md)).
4. Only the request that inserted the row calls the bank, outside any transaction, with a 2 s
   connect and 8 s read timeout and no automatic retry.
5. The bank client turns every answer, or the lack of one, into a result. It never throws for
   anything the bank does. The service stores the outcome and returns 201.

A retry with the same key reads the stored payment. It is replayed if the request matches,
refused with 422 if it does not, and answered with 409 if the original is still `PENDING`.

The [sequence diagrams](diagrams/sequence.md) show each path.

## Decline reasons

HTTP 201 means the gateway recorded a payment. `Declined` means the payment is not authorized
as far as the gateway knows, not that the issuer refused it. The exercise defines only
`Authorized` and `Declined` for processed payments, so `decline_reason` carries the difference.
A client that checks only `status` could pay again while an `outcome_unknown` hold still
exists. POST, a same-key retry and GET return the same stored result.

| Request or bank result                               | POST response                    | Interpretation                                                        |
|------------------------------------------------------|----------------------------------|-----------------------------------------------------------------------|
| Malformed JSON or invalid key header                 | 400                              | Fix the request. No bank call.                                        |
| Invalid payment fields                               | 422 Rejected                     | No payment created or sent.                                           |
| Odd final digit                                      | 201 Authorized                   | The simulator approved the hold.                                      |
| Even nonzero final digit                             | 201 Declined, `issuer_declined`  | The issuer explicitly refused.                                        |
| Final zero (503) or failed connection before sending | 201 Declined, `bank_unavailable` | We assume the simulator processed nothing.                            |
| Lost, late or unusable reply, or a non-UUID code     | 201 Declined, `outcome_unknown`  | A hold may exist. Reconcile with the bank before any further attempt. |

## Retries and lost replies

Keep the **same key and body** for the same payment. Never switch keys to bypass an uncertain
result. In `PaymentGatewayService.process` the order matters:

1. The request is validated, including expiry, before a replay is looked up. A retry after the
   card expires gets 422. Use GET with the original ID to read the stored payment.
2. A `PENDING` reservation is committed. PostgreSQL enforces a unique pair of merchant ID and
   idempotency key, so only the winner can call the bank. Keys have no scheduled expiry.
3. The bank is called outside the transaction, and the outcome is committed separately. A
   matching completed POST replays that outcome, including an unknown result.

Retries are matched on the stored last four digits, expiry, currency and amount. A mismatch
returns 422, even while pending. Two cards with the same last four digits and expiry match, and
a CVV change is invisible. Use one key per distinct payment.

Keys are stored as sent, so make them opaque and non-sensitive. A random UUID is best. The
gateway refuses a key equal to the card number with 400 before storing anything, but it cannot
recognise other secrets in a key.

A crash between the two commits can leave a reservation even if the bank placed a hold (see
the [sequence diagram](diagrams/sequence.md#create-a-payment)). A matching POST or the owning
merchant's GET then returns 409 with `Retry-After: 2`. A persistent 409 needs manual
reconciliation, as does a completed `outcome_unknown`. The simulator offers no lookup to
resolve these automatically.

This read-only query counts reservations pending for over a minute, an example investigation
threshold. Age alone cannot show whether the bank authorized a payment.

```bash
docker compose exec postgres psql -U payment_gateway -d payment_gateway -c "
  SELECT count(*) AS pending_count, min(created_at) AS oldest_pending
  FROM payments
  WHERE status = 'PENDING'
    AND created_at < now() - interval '1 minute';"
```

## Components

| Package         | Responsibility                                                                                   |
|-----------------|--------------------------------------------------------------------------------------------------|
| `configuration` | Security chains, merchant credentials, strict JSON parsing, bean validation.                     |
| `controller`    | HTTP mapping: status codes, `Location` and the replay header.                                    |
| `service`       | The payment flow, idempotency decisions and metrics.                                             |
| `client`        | The bank call and the mapping of its answers to a `BankResult`.                                  |
| `repository`    | Explicit SQL through `JdbcClient` ([ADR 0004](adr/0004-postgres-with-jdbcclient-and-flyway.md)). |
| `exception`     | Maps domain exceptions to Problem Details.                                                       |
| `logging`       | Adds merchant and payment IDs to every log line.                                                 |

See the [component diagram](diagrams/component.md).

## Data

One table, `payments`, holds each payment with its merchant, idempotency key, status and
outcome. The gateway keeps only the card's last four digits and expiry. It never stores or logs
the full card number or the CVV
([ADR 0002](adr/0002-store-only-the-last-four-digits-and-expiry.md)). The bank's authorization
code is stored but never returned to merchants. See the [ER diagram](diagrams/er.md).

## Operations

- **Ports.** The API listens on 8090. Probes and metrics listen on 8091, which needs no
  credentials and must stay on a private network.
- **Health.** Liveness checks the process. Readiness checks PostgreSQL. Neither checks the bank,
  so a bank outage leaves existing payments readable.
- **Metrics.** Prometheus at `/actuator/prometheus`: `payments_total` by status, decline reason
  and currency, and `bank_requests_seconds` by outcome.
- **Logs.** The `docker` profile writes ECS JSON with trace, merchant and payment IDs. An
  `outcome_unknown` is logged as a warning, since the bank may hold funds for it.

## Walkthrough

With the stack running (`docker compose up --build --wait`), run the blocks in order in one
Bash session. Use synthetic cards only.

```bash
api=http://localhost:8090/api/v1/payments
a=merchant-a:merchant-a-demo-password
b=merchant-b:merchant-b-demo-password
year=$(($(date +%Y) + 2))
key=$(od -An -N16 -tx1 /dev/urandom | tr -d ' \n')

pay() {
  curl -sS -D /dev/stderr -u "$a" "$api" \
    -H "Idempotency-Key: $1" -H 'Content-Type: application/json' \
    -d "{\"card_number\":\"222240534324887$2\",\"expiry_month\":4,\"expiry_year\":$year,
         \"currency\":\"GBP\",\"amount\":$3,\"cvv\":\"123\"}"
}

payment=$(pay "$key" 7 1050)             # 201 Authorized
echo "$payment" | jq .
id=$(echo "$payment" | jq -er .id)
curl -si -u "$a" "$api/$id"             # 200, same payment
curl -si -u "$b" "$api/$id"             # 404, as for an absent ID
```

Compare the bank call counts before and after a replay and an invalid request. Neither should
change them. The replay returns the same ID and `Idempotent-Replayed: true`.

```bash
management=http://localhost:8091/actuator
counts() {
  curl -fsS "$management/prometheus" | grep -E '^(bank_requests_seconds_count|payments_total)'
}
counts
pay "$key" 7 1050 | jq .                # 201, replay
pay "$key-invalid" 7 0 | jq .           # 422 Rejected, zero amount
counts
```

Compare an issuer refusal with a simulator outage. Look for `declined` versus `unavailable` in
the bank timer and the matching decline reasons in `payments_total`. Use the payment ID to find
the JSON log entry.

```bash
pay "$key-issuer" 8 1050 | jq .
pay "$key-outage" 0 1050 | jq .
counts
docker compose logs --no-log-prefix payment-gateway | grep bank_unavailable | tail -1
curl -fsS "$management/health/readiness"
```

## Known limits

- A payment left `PENDING` by a crash answers 409 until someone reconciles it with the bank.
- After an `outcome_unknown`, a merchant that retries with a new key may place a second hold.
- HTTP Basic, demo passwords and plain HTTP are for local use only. A deployment needs TLS,
  managed credentials, rate limiting at the edge and private management access.
