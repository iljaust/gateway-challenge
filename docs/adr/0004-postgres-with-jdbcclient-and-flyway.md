# PostgreSQL with JdbcClient and Flyway

Payments are stored in **PostgreSQL** in one `payments` table, accessed with Spring's
**`JdbcClient`** and explicit SQL. **Flyway** owns the schema.

The SQL is part of the payment's correctness, so it is written out rather than generated. The
reservation is a conflict-tolerant insert that commits on its own before the bank call
([ADR 0001](0001-idempotency-through-a-committed-pending-reservation.md)). Every lookup filters by
merchant, so another merchant's payment is simply not found. Check constraints keep status,
decline reason and failure detail consistent even if the code is wrong.

## Considered Options

- **The skeleton's in-memory map**: rejected. It loses every payment on restart and cannot enforce
  one payment per key across instances.
- **JPA / Hibernate**: rejected. A unique-constraint violation on flush leaves the session
  unusable, and flush ordering hides the statement order that matters here.
- **Spring Data JDBC**: rejected. The statements that matter would still be hand-written queries,
  under an extra abstraction.
- **H2 in tests**: rejected. Its `on conflict` and concurrency differ from PostgreSQL.
  Integration tests use PostgreSQL through Testcontainers, and the `test` task stays Docker-free.

## Consequences

- Running locally needs PostgreSQL. Compose starts it with dev-only credentials, overridden by
  `DB_URL`, `DB_USERNAME` and `DB_PASSWORD`.
- The Hikari connection timeout is 2 s, so a database outage fails a request quickly instead of
  holding it.
