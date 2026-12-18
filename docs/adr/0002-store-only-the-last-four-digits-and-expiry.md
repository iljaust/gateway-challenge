# Store only the last four digits and expiry

The gateway stores **only the last four digits, expiry month and expiry year** of a card. The
full card number and the CVV exist only in memory while the request is handled. They are sent to
the bank and never written to the database, logs or error responses.

- PCI DSS forbids keeping the CVV after authorization, even encrypted.
- Without the full card number the database stays out of the strictest PCI scope, and nothing
  the gateway does needs it.
- Types that carry card data print the number masked and the CVV as `***`. The bank client keeps
  only exception types, since messages may quote the bank's reply, and it does not follow
  redirects, which would resend the card to another host.
- The bank's authorization code is stored for capture and reconciliation but never returned.

## Considered Options

- **Encrypting the full card number**: rejected. It brings key management and full PCI scope for
  a feature the gateway does not have. If one is needed, the path is tokenization in a vault.
- **A plain hash of the card number** for exact retry matching: rejected. Card numbers are short
  and structured, so every candidate can be hashed until one matches.

## Consequences

- Retry matching uses the stored fields alone, so a CVV change is invisible and two cards sharing
  last four digits and expiry match
  ([ADR 0001](0001-idempotency-through-a-committed-pending-reservation.md)).
- Tests check the stored row and captured logs for the card number and CVV, so adding card data
  becomes a deliberate decision.
- Idempotency keys are stored verbatim. The gateway refuses a key equal to the card number but
  cannot recognise other secrets in a key.
