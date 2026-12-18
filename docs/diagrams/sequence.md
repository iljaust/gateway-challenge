# Sequence diagrams

## Create a payment

The `PENDING` row is committed before the bank is called, so only one request per merchant and
key reaches the bank
([ADR 0001](../adr/0001-idempotency-through-a-committed-pending-reservation.md)).
Every bank result ends the payment as `Authorized` or `Declined`
([ADR 0003](../adr/0003-unknown-bank-outcomes-are-declined-with-a-reason.md)).

```mermaid
sequenceDiagram
  autonumber
  actor M as Merchant
  participant S as Security filter
  participant C as Controller
  participant P as PaymentGatewayService
  participant R as PaymentsRepository
  participant DB as PostgreSQL
  participant BC as HttpBankClient
  participant B as Bank
  M ->> S: POST /api/v1/payments<br/>Basic auth, Idempotency-Key, JSON body
  alt missing or wrong credentials
    S -->> M: 401
  end
  S ->> C: authenticated merchant
  C ->> C: parse and validate body, check key
  alt malformed JSON or invalid key
    C -->> M: 400
  else invalid fields
    C -->> M: 422 Rejected
  end
  C ->> P: process(merchant, key, request)
  alt card expired
    P -->> M: 422 Rejected
  end
  P ->> R: insertPending(payment)
  R ->> DB: insert ... on conflict do nothing returning id
  DB -->> R: id (new key)
  P ->> BC: authorize(card, amount)
  BC ->> B: POST /payments
  B -->> BC: answer, 503, timeout or nothing usable
  BC -->> P: BankResult
  Note over P, DB: a crash here leaves the row PENDING
  P ->> R: complete(Authorized or Declined)
  R ->> DB: update payments
  P -->> C: ProcessedPayment
  C -->> M: 201, Location: /api/v1/payments/{id}
```

## Retry with a used key

When the insert finds the key already used, the service reads the original payment and never
calls the bank.

```mermaid
sequenceDiagram
  autonumber
  actor M as Merchant
  participant P as PaymentGatewayService
  participant R as PaymentsRepository
  participant DB as PostgreSQL
  M ->> P: POST with a key used before
  P ->> R: insertPending(payment)
  R ->> DB: insert ... on conflict do nothing returning id
  DB -->> R: no row
  P ->> R: findByIdempotencyKey(merchant, key)
  R -->> P: original payment
  alt different card digits, expiry, currency or amount
    P -->> M: 422 /problems/idempotency-key-reused
  else original still PENDING
    P -->> M: 409 /problems/payment-in-progress, Retry-After: 2
  else original completed
    P -->> M: 201 stored result, Idempotent-Replayed: true
  end
```

## Retrieve a payment

```mermaid
sequenceDiagram
  autonumber
  actor M as Merchant
  participant C as Controller
  participant P as PaymentGatewayService
  participant DB as PostgreSQL
  M ->> C: GET /api/v1/payments/{id}, Basic auth
  alt id is not a UUID
    C -->> M: 404
  end
  C ->> P: getPayment(id, merchant)
  P ->> DB: select where id and merchant_id match
  alt not found or another merchant's
    P -->> M: 404
  else PENDING
    P -->> M: 409, Retry-After: 2
  else completed
    P -->> M: 200 payment
  end
```
