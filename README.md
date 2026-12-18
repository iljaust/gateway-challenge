# Payment gateway

This Java 17 / Spring Boot solution to the
[Checkout.com exercise](https://github.com/cko-recruitment/) lets a merchant authorize a card
payment and retrieve it by ID.

- [Service overview](docs/service-overview.md): behaviour, decline reasons, retries and a
  walkthrough of the API.
- [OpenAPI contract](docs/openapi.yaml), [diagrams](docs/diagrams/) and
  [architecture decisions](docs/adr/).

## Requirements

- **Running the stack**: Docker with Compose v2 (supporting `--wait`), and free loopback ports
  8090 (API), 8091 (management), 5432 (PostgreSQL), 8080 and 2525 (bank simulator). Docker
  builds the JAR.
- **Smoke test and examples**: Bash, curl, jq and standard Unix tools.
- **Gradle tests**: JDK 17 and the included wrapper. Integration tests also need Docker.

## Run

```bash
docker compose up --build --wait   # gateway, PostgreSQL and bank simulator
./scripts/smoke-test.sh            # each simulator outcome, then each payment read back
```

Compose sets up two **local-only** HTTP Basic merchants:

```bash
curl -si -u merchant-a:merchant-a-demo-password \
  http://localhost:8090/api/v1/payments/00000000-0000-0000-0000-000000000000   # 404
```

Stop the stack:

```bash
docker compose down      # keep the database
docker compose down -v   # reset the database
```

## Test

```bash
./gradlew test              # Docker-free tests
./gradlew integrationTest   # PostgreSQL and a WireMock bank via Testcontainers
./gradlew check             # both suites
```

The tests run independently of Compose.

## Original candidate instructions

Read the [upstream instructions](https://github.com/cko-recruitment/) before starting.
Leave the supplied [bank simulator configuration](imposters/) and
[formatting rules](.editorconfig) unchanged. **Feel free to change the structure of the solution,
use a different library etc.**
