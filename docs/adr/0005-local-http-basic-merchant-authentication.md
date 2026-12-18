# Local HTTP Basic merchant authentication

The gateway must know which merchant is calling, to scope payments and idempotency keys. For this
exercise it uses Spring Security **HTTP Basic** with configured merchants. The username is the
merchant ID, and the authenticated principal is its only source: no header or body field can name
a merchant.

Passwords come from `MERCHANT_A_PASSWORD` and `MERCHANT_B_PASSWORD`, with no defaults, so the
service refuses to start without them. They are checked against bcrypt hashes made at startup.
Requests are stateless. Failed authentication gets 401 with a Basic challenge and a generic
Problem Details body. Ownership is enforced by scoping every lookup to the merchant, so another
merchant's payment is 404, not 403.

## Considered Options

- **Verifying merchant JWTs**: built, then replaced. It needed key generation, a token-minting
  script and OAuth dependencies just to let a reviewer send one request.
- **Trusting an `X-Merchant-Id` header**: rejected. Any caller could claim to be any merchant.
- **API keys in a merchants table**: rejected. It adds a schema and provisioning to reach the same
  place as configured Basic users.

## Consequences

- Basic sends the password with every request. That is acceptable only locally, on loopback and
  with synthetic data. Production would terminate TLS at the edge and authenticate merchants with
  an identity provider. The gateway would then derive the merchant from what the edge verified.
- Adding a merchant is configuration only.
- CSRF protection stays off: there are no sessions or cookies, and a cross-site page cannot send
  a JSON body with an `Idempotency-Key` header without a CORS preflight, which the gateway rejects.
