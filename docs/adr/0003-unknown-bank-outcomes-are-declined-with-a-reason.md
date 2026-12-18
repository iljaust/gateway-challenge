# Unknown bank outcomes are Declined with a reason

The exercise defines `Authorized` and `Declined` for processed payments, and `Rejected` for
requests that never reach the bank. A bank call can also fail, and a failure after sending means
the bank may have placed a hold. The gateway records **every bank result as Authorized or
Declined** and adds a `decline_reason` that says what the gateway knows about the hold:

| Bank result                                                                                | `decline_reason`   | Hold? |
|--------------------------------------------------------------------------------------------|--------------------|-------|
| `authorized: false`                                                                        | `issuer_declined`  | No    |
| Connection refused or connect timeout: nothing was sent                                    | `bank_unavailable` | No    |
| 503: the bank received the request but refused to process it                               | `bank_unavailable` | No    |
| Read timeout, lost connection, other status, unreadable body, or authorized without a UUID | `outcome_unknown`  | Maybe |

The bank client never throws for anything the bank does. It returns a `BankResult` whose outcome
an exhaustive `switch` maps to the stored payment. The bank is not retried automatically. An
`outcome_unknown` is logged as a warning and keeps an internal `failure_detail` (`BANK_TIMEOUT`
or `BANK_NO_USABLE_ANSWER`) that is never returned.

## Considered Options

- **A 5xx error or a new `Failed` status**: rejected. The merchant's answer would carry no
  payment ID to look up later, and a new status breaks the shape the exercise defines.
- **A distinct error response that carries the payment ID and reconciliation guidance**, used
  only when a hold may exist: rejected for this exercise, though a real API should weigh it. It
  is harder to misread than `Declined`, but POST, replay and GET would then need a status or
  response shape the exercise does not define. The OpenAPI 201 description and examples tell
  clients to read `decline_reason` instead.
- **Naming the cause publicly** (`bank_timeout`): rejected. The merchant's decision depends only
  on whether a hold may exist, not on what failed.
- **Retrying the bank or a circuit breaker**: rejected. Without bank idempotency a retry can place
  a second hold, and with one simulator a breaker adds code but no demonstrable benefit.

## Consequences

- Clients must read `decline_reason`, not only `status`. A client that sees `Declined` and pays
  again with a new key may stack a second hold after `outcome_unknown`.
- A connect timeout counts as `bank_unavailable`, since nothing was sent.
- An authorization code must be a UUID, as the simulator sends. Anything else, such as the card
  number echoed back or a code with a NUL character, is neither stored nor logged. The format
  is an assumption about this simulator: confirm a real bank's contract before reusing it.
- A timeout while the reply is still arriving is recorded as `BANK_NO_USABLE_ANSWER`, not
  `BANK_TIMEOUT`, because the HTTP client closes the stream instead of reporting a timeout.
