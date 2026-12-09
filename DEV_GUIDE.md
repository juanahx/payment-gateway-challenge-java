# Developer Guide

Common commands for building, testing, running and debugging the payment gateway locally.

## Shell shortcuts (optional, local only)

The following zsh aliases (~/.zshrc) wrap the commands below. The full commands work everywhere;
the aliases are a local convenience and are not part of the repository.

| Alias    | Expands to                                            |
|----------|--------------------------------------------------------|
| `cko`       | `cd ~/Workspace/payment-gateway-challenge-java`      |
| `cko-bank`  | `docker-compose up` (start bank simulator)           |
| `cko-run`   | `./gradlew bootRun` (start gateway on :8090)         |
| `cko-test`  | `./gradlew test` (run all tests)                     |
| `cko-build` | `./gradlew build` (compile + tests + jar)            |


## Prerequisites

- JDK 17
- Docker (for the acquiring bank simulator)

## Build & Test

```bash
./gradlew compileJava    # compile only (fastest syntax check)
./gradlew test           # compile + run all tests
./gradlew build          # compile + tests + jar (CI equivalent)
./gradlew clean          # remove build artifacts
```

### Working with tests

```bash
# Force a real re-run (Gradle skips tests when nothing changed — "up-to-date")
./gradlew test --rerun-tasks

# Run a single test class or filter by name
./gradlew test --tests "PaymentGatewayServiceTest"
./gradlew test --tests "*idempotency*"

# HTML report per test case (generated on every test run)
open build/reports/tests/test/index.html

# Raw results (JUnit XML, one file per test class)
ls build/test-results/test/
```

The build already configures `testLogging` to print every test with
`PASSED / FAILED / SKIPPED` to the console — note this output only appears when the
tests actually execute: if Gradle reports `up-to-date`, force a re-run with
`--rerun-tasks`.

### Run with a different bank URL

The gateway's bank URL is configuration, not code:

```bash
ACQUIRING_BANK_URL=http://localhost:18080 ./gradlew bootRun
```

## Test coverage (JaCoCo)

The build applies the JaCoCo plugin — every `./gradlew test` run automatically
generates a coverage report (via `finalizedBy jacocoTestReport`):

```bash
open build/reports/jacoco/test/html/index.html   # drill down to per-class, per-line
```

Colours in the per-class pages: green = covered, yellow = partially covered branch,
red = not covered. The XML report (for CI tools like SonarQube) can be enabled with
`jacocoTestReport { reports { xml.required = true } }` if ever needed.

Current snapshot: overall 98% (62 tests, incl. 5 Testcontainers integration tests) — Service 95%, Validator 88%, Controller/Repository/Model
100%, PostPaymentRequest 100%. AcquiringBankClient 100% is exercised by
AcquiringBankClientTest via MockRestServiceServer — wire format, Authorized/Declined
mapping, and every failure translation (503, timeout, malformed body, empty body) —
all without Docker.

## Run locally

Start both components:

```bash
# Terminal 1 — acquiring bank simulator (listens on :8080 by default)
docker-compose up

# Terminal 2 — gateway (listens on :8090)
./gradlew bootRun
```

### If host port 8080 is already taken

On machines where something else already listens on 8080 (e.g. a local WebDAV or dev
server), remap the simulator to a different host port without touching the tracked
`docker-compose.yml` — create a local-only `docker-compose.override.yml` (already
excluded from git via `.git/info/exclude`):

```yaml
services:
  bank_simulator:
    ports: !override
      - "2525:2525"
      - "18080:8080"   # host 18080 -> container 8080
```

Then point the gateway at it — the bank URL is externalised configuration:

```bash
ACQUIRING_BANK_URL=http://localhost:18080 ./gradlew bootRun
```

The gateway defaults to `http://localhost:8080` when the variable is absent
(see `acquiring-bank.url` in `application.properties`).

Or run the packaged jar instead of `bootRun`:

```bash
./gradlew bootJar
java -jar build/libs/payment-gateway-0.0.1-SNAPSHOT.jar
```

Verify the app is up: `lsof -nP -iTCP:8090 -sTCP:LISTEN`

## Exercise the API

```bash
# Authorized (card number ends in an odd digit)
curl -s -X POST http://localhost:8090/payment -H "Content-Type: application/json" \
  -d '{"card_number":"2222405343248877","expiry_month":12,"expiry_year":2030,"currency":"GBP","amount":100,"cvv":"123"}'

# Declined (even digit)
curl -s -X POST http://localhost:8090/payment -H "Content-Type: application/json" \
  -d '{"card_number":"2222405343248878","expiry_month":12,"expiry_year":2030,"currency":"GBP","amount":100,"cvv":"123"}'

# Bank unavailable (zero digit → simulator 503 → gateway 502)
curl -s -X POST http://localhost:8090/payment -H "Content-Type: application/json" \
  -d '{"card_number":"2222405343248870","expiry_month":12,"expiry_year":2030,"currency":"GBP","amount":100,"cvv":"123"}'

# Rejected (invalid request → 400, bank never called; all violations reported)
curl -s -X POST http://localhost:8090/payment -H "Content-Type: application/json" \
  -d '{"card_number":"abc","expiry_month":13,"expiry_year":2020,"currency":"JPY","amount":-1,"cvv":"1"}'

# Idempotent retry (same key + same body → original response replayed)
curl -s -X POST http://localhost:8090/payment -H "Content-Type: application/json" \
  -H "Idempotency-Key: my-key-1" \
  -d '{"card_number":"2222405343248877","expiry_month":12,"expiry_year":2030,"currency":"GBP","amount":100,"cvv":"123"}'

# Retrieve a payment (use the id from a previous response)
curl -s http://localhost:8090/payment/<id>
```

Swagger UI: http://localhost:8090/swagger-ui/index.html

## Debugging

- **IDE debug (IntelliJ / VS Code)**: set breakpoints (e.g. `PaymentGatewayService.replayIfKnown`),
  then start `PaymentGatewayApplication` in Debug mode and hit the API with curl.
- **Attach to a running jar**:

  ```bash
  java -agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=*:5005 \
    -jar build/libs/payment-gateway-0.0.1-SNAPSHOT.jar
  # then attach your IDE to localhost:5005
  ```

- **Port already in use**: `kill $(lsof -t -iTCP:8090 -sTCP:LISTEN)`
- Useful test report: failing tests are listed per class under `build/test-results/test/`.

## Troubleshooting

| Symptom | Likely cause / fix |
|---|---|
| Every valid POST returns 502 | Bank simulator not running — `docker-compose up` first |
| `Unable to locate a Java Runtime` | Set `JAVA_HOME` to a JDK 17 install |
| Gradle distribution download is slow | Point `gradle-wrapper.properties` `distributionUrl` at a local mirror, then revert before committing |
| Tests fail with connection errors | Bank simulator stubs are only needed by integration-style tests; unit tests run standalone |
