# Instructions for candidates

This is the Java version of the Payment Gateway challenge. If you haven't already read this [README.md](https://github.com/cko-recruitment/) on the details of this exercise, please do so now.

## Requirements
- JDK 17
- Docker

## Template structure

src/ - A skeleton SpringBoot Application

test/ - Some simple JUnit tests

imposters/ - contains the bank simulator configuration. Don't change this

.editorconfig - don't change this. It ensures a consistent set of rules for submissions when reformatting code

docker-compose.yml - configures the bank simulator


## API Documentation
For documentation openAPI is included, and it can be found under the following url: **http://localhost:8090/swagger-ui/index.html**

**Feel free to change the structure of the solution, use a different library etc.**
## Run the merchant API locally

Start the database and simulator with `docker compose up -d --wait`. Set
`MERCHANT_A_PASSWORD` and `MERCHANT_B_PASSWORD` to distinct local passwords and
run `./gradlew bootRun`. Use HTTP Basic with merchant-a or merchant-b on port 8090.
See the [API contract](docs/openapi.yaml) for request and retry details.
