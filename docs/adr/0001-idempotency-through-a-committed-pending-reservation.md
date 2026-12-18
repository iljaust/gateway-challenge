# Idempotency through a committed PENDING reservation

The bank has no idempotency, lookup or reversal, so a second call for the same payment could
place a second hold. The gateway therefore makes its own API idempotent: every
`POST /api/v1/payments` must carry an `Idempotency-Key`, and for each merchant and key **the bank
is called at most once**, whatever mix of retries, concurrency and restarts follows.

The key is stored on the payment row. One statement decides who may call the bank:

```sql
insert into payments (...)
values (...) on conflict (merchant_id, idempotency_key) do nothing
returning id
```

The row is inserted as `PENDING` and committed **before** the bank call, so every bank call has
a record and no transaction or lock is held during network I/O. The request that gets an ID back
calls the bank. Any other request with that key reads the original and:

- gets **422** `/problems/idempotency-key-reused` if the card's last four digits, expiry,
  currency or amount differ;
- gets **409** `/problems/payment-in-progress` with `Retry-After: 2` if it is still `PENDING`;
- otherwise gets the stored result replayed as 201 with `Idempotent-Replayed: true`.

Keys never expire. Body validation and the card expiry check run before the key is used, so an
invalid request stores nothing.

## Considered Options

- **A separate `idempotency_keys` table with a TTL**: rejected. A retry after expiry looks new
  and authorizes the card again. A second charge costs more than storing a key.
- **Locking the row during the bank call** so duplicates wait: rejected. A slow bank would hold
  database connections and pile up waiting requests.
- **An optional key**: rejected. The requests that most need a safe retry are those whose reply
  was lost.
- **A keyed hash (HMAC) of the full request** to compare retries exactly: It
  needed a managed secret and a column, for a case only a client bug produces.
- **Settling stale `PENDING` rows on the next touch**: It needed a threshold
  longer than every timeout, a guarded update and race handling, and it still guessed the outcome.
- **Guarding the completing update** (`and status = 'PENDING'`, failing unless one row changes):
  not done. The request that inserted the row is the only writer and completes it once, so
  the guard has no reachable case to protect. Adding a second writer, such as a reconciliation
  job, would need the guard first, so that neither writer can overwrite a final outcome.

## Consequences

- A merchant makes one key per payment attempt (a random UUID is best) and reuses it only to
  retry that attempt.
- A crash after the insert leaves the row `PENDING`. Retries and reads get 409 until it is
  reconciled with the bank. Production would add a reconciliation job against the bank's records,
  together with the guarded update above.
- Two cards with the same last four digits and expiry are indistinguishable to a retry, since
  nothing more of the card is kept ([ADR 0002](0002-store-only-the-last-four-digits-and-expiry.md)).
