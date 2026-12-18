# ER diagram

The gateway stores payments in a single table. Merchants are not stored: they are configured
accounts, and `merchant_id` holds the authenticated username.

```mermaid
erDiagram
  MERCHANT ||--o{ PAYMENTS: makes

  MERCHANT {
    string id "configured username, not a table"
  }

  PAYMENTS {
    uuid id PK
    varchar_64 merchant_id UK "unique with idempotency_key"
    varchar_255 idempotency_key UK "as sent by the merchant"
    varchar_16 status "PENDING, AUTHORIZED, DECLINED"
    varchar_32 decline_reason "only when DECLINED"
    varchar_32 failure_detail "only for OUTCOME_UNKNOWN, internal"
    text authorization_code "from the bank, never returned"
    char_4 card_last_four
    smallint expiry_month
    smallint expiry_year
    char_3 currency
    bigint amount "minor units"
    timestamptz created_at
    timestamptz updated_at
  }
```

## Constraints

| Constraint                                         | Rule                                                                                    |
|----------------------------------------------------|-----------------------------------------------------------------------------------------|
| `payments_merchant_id_idempotency_key_key`         | One payment per merchant and key. The idempotency guarantee rests on it.                |
| `status` check                                     | `PENDING`, `AUTHORIZED` or `DECLINED`.                                                  |
| `decline_reason` check                             | `ISSUER_DECLINED`, `BANK_UNAVAILABLE` or `OUTCOME_UNKNOWN`.                             |
| `payments_declined_has_reason`                     | A row has a decline reason if and only if it is `DECLINED`.                             |
| `payments_failure_detail_only_for_unknown_outcome` | `BANK_TIMEOUT` or `BANK_NO_USABLE_ANSWER` appears only on an `OUTCOME_UNKNOWN` decline. |

## Lifecycle

```mermaid
stateDiagram-v2
  [*] --> PENDING: insert, before the bank call
  PENDING --> AUTHORIZED: bank approved
  PENDING --> DECLINED: refused, unavailable or unknown
  AUTHORIZED --> [*]
  DECLINED --> [*]
```

The full card number and CVV have no column
([ADR 0002](../adr/0002-store-only-the-last-four-digits-and-expiry.md)). The schema is created by
the Flyway migration `V1__create_payments.sql`.
