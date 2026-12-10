# Test and acceptance evidence

Outputs of a full run of every test suite and every acceptance check, taken from
a clean stack (empty volumes). The checks are the ones documented in
[../testing.md](../testing.md).

The GitHub Actions workflow `.github/workflows/ci.yml` runs these same steps on
pull requests and pushes to `main`. On the delivery fork it could not run
because the account's Actions are locked by a billing issue, so these local
runs are the evidence.

## Environment

| Item | Value |
|------|-------|
| Date | 2026-12-10 |
| Commit | `25acf3a` (`git rev-parse --short HEAD`) |
| OS / architecture | macOS 26.0 (Darwin 25.0.0), arm64 |
| Docker | 28.3.3 |
| Docker Compose | v2.39.2-desktop.1 |
| Node.js | v24.19.0 |
| Java used for the orders suite | OpenJDK 25 (Homebrew). The pom compiles with `release 21`; CI uses Temurin 21 |
| uv | 0.13.13 |
| Stack start command | `BUILDX_BUILDER=ss-probe docker compose --env-file .env.example up -d --build --wait` (the BuildKit builder is an isolated `docker-container` builder, see the README) |

Output files are trimmed of progress noise, redacted of tokens and have the
local home directory replaced by `~`.

## Runs

| Run | Command | Result | File |
|-----|---------|--------|------|
| Orders | `npx nx run orders:test --skip-nx-cache` | 267 tests, 0 failures, 0 errors, 0 skipped, BUILD SUCCESS | [orders-test.txt](orders-test.txt), [orders-surefire-summary.txt](orders-surefire-summary.txt), [orders-surefire-tests.txt](orders-surefire-tests.txt) |
| Products | `npx nx run products:test --skip-nx-cache` | 101 passed, 1 warning (a deprecation notice from the test client) | [products-test.txt](products-test.txt) |
| Users, unit | `npx nx run users:test --skip-nx-cache` (first part) | 11 files, 68 tests passed | [users-test.txt](users-test.txt) |
| Users, e2e | `npx nx run users:test --skip-nx-cache` (second part) | 12 files, 110 tests passed | [users-test.txt](users-test.txt) |
| Gateway | `npx nx run gateway:test --skip-nx-cache` | 131 assertions, 131 passed, 0 failed | [gateway-test.txt](gateway-test.txt) |
| Stack | `docker compose --env-file .env.example ps` | 9 services running and healthy; the one-shot `users-seed` finished before `up --wait` returned | [compose-ps.txt](compose-ps.txt) |
| Seed check | `scripts/verify-seed.sh http://localhost:8088` | all checks OK, 4 sample orders, re-running the seed is a no-op | [verify-seed.txt](verify-seed.txt) |
| Privilege check | `COMPOSE_ENV_FILE=.env.example scripts/verify-order-db-privileges.sh` | all checks passed, migrations V1..V9 applied | [verify-order-db-privileges.txt](verify-order-db-privileges.txt) |
| Login throttle | `COMPOSE_ENV_FILE=.env.example scripts/verify-login-throttle.sh` | OK on the rerun (see the note below) | [verify-login-throttle.txt](verify-login-throttle.txt), [verify-login-throttle-first-attempt.txt](verify-login-throttle-first-attempt.txt) |
| End-to-end | `npx nx run e2e:e2e --skip-nx-cache` | 10 tests, 10 passed, 0 failed | [e2e.txt](e2e.txt) |
| Postman (after a 61 s wait) | `npx --yes newman@6 run docs/postman/secure-shop.postman_collection.json --env-var baseUrl=http://localhost:8088 --color off` | 49 requests, 70 assertions, 0 failed | [newman.txt](newman.txt) |
| Orders API examples | `curl` through the gateway | real requests and responses, tokens redacted | [orders-api-examples.txt](orders-api-examples.txt) |

The orders, products, users and gateway suites ran first, one after the other
(`NX_NO_CLOUD=true`, `NX_DAEMON=false`). The live checks then ran in the order
of the CI job: `ps`, seed, privileges, throttle, e2e, a 61 second wait, newman.

Note on the login throttle. The first attempt failed: client A got
`401 401 401 401 429 429 429` instead of five 401 responses
([verify-login-throttle-first-attempt.txt](verify-login-throttle-first-attempt.txt)).
`verify-seed.sh` ends with `docker compose run --rm orders-seed`, which logs in
once from a throw-away container. The script's client A, started seconds later,
was given the same container address (Docker reuses the lowest free address),
so one login of its budget was already spent. After waiting more than a minute
the script was run again from the repository root and passed. The script does
not wait or use a fixed network address, so run it a minute after
`verify-seed.sh` when running them by hand.

## Mandatory test cases

Test names come from [../testing.md](../testing.md), section 4. "Line" is the
line of the test in `orders-surefire-tests.txt`, which lists every test case of
the run with its status (all `PASS`); the class summary is in
`orders-test.txt` and `orders-surefire-summary.txt`.

| Requirement | Test | Cases | Result | Evidence |
|-------------|------|-------|--------|----------|
| 1. A valid creation | `OrderCreationIntegrationTests#aFullCreationPersistsTheOrderItsItemsAndTheReferenceRows` | 1 | PASS | `orders-surefire-tests.txt` line 31 |
| | e2e step 5, the client creates an order priced by the server | 1 | PASS | `e2e.txt` line 11 |
| | Postman folder "04 Client orders (CLIENTE)", create order (201) | 1 | PASS | `newman.txt` lines 80-82 |
| 2. A rejection for lack of authorization | `OrderCreationRejectionIntegrationTests#aRequestWithoutATokenIs401AndWritesNothing` | 1 | PASS | `orders-surefire-tests.txt` line 48 |
| | `OrderCreationRejectionIntegrationTests#aRoleThatMayNotCreateIs403AndWritesNothing` | 2 (`ADMIN`, `OPERADOR`) | PASS | lines 46-47 |
| | `OrderStatusIntegrationTests#anOperatorCannotChangeTheStatusOfAnOrderTheyOwn` | 1 | PASS | line 105 |
| 3. A rejection for invalid data | `OrderCreationRejectionIntegrationTests#invalidDataIs400AndWritesNothing` | 7 | PASS | lines 39-45 |
| | `OrderCreationRejectionIntegrationTests#anUnknownProductIs422AndWritesNothing` | 1 | PASS | line 49 |
| | `OrderCreationRejectionIntegrationTests#insufficientStockIs409AndWritesNothing` | 1 | PASS | line 50 |
| 4. The direct application of a database constraint | `AmountInvariantsTests#subtotalThatIsNotPriceTimesQuantityIsRejected` | 1 | PASS | line 155 |
| | `AmountInvariantsTests#negativeUnitPriceIsRejected` | 1 | PASS | line 158 |
| | `OrderStatusTransitionTests#forbiddenTransitionsAreRejected` | 8 | PASS | lines 167-174 |
| | `OrderUserTriggersTests#orderForNonClientUserIsRejected` | 1 | PASS | line 188 |
| | `ReferenceTablesTests#orderForUnknownUserIsRejectedByForeignKey` | 1 | PASS | line 203 |
| 5. The rollback of a transaction after a failure | `OrderCreationRollbackIntegrationTests#aFailureAfterTheOrderRowIsWrittenLeavesNoPartialOrder` | 1 | PASS | line 51 |
| | `DependencyTimeoutIntegrationTests#aStalledReservationIsFollowedByAReleaseSoNoStockStaysHeld` | 1 | PASS | line 15 |
| | `OrderEditIntegrationTests#aDatabaseRejectionAfterTheReservationRestoresThePreviousQuantities` | 1 | PASS | line 59 |
| 6. The final database state after each rejected operation | `OrderCreationRejectionIntegrationTests` (all 12 cases end with `assertNothingWasWritten`) | 12 | PASS | `orders-test.txt` line 29, lines 39-50 of the tests file |
| | `OrderStatusIntegrationTests#anInvalidTransitionIs409AndChangesNothing` | 10 | PASS | lines 92-101 |
| | `OrderEditIntegrationTests#aQuantityBeyondTheStockIs409AndNothingChanges` | 1 | PASS | line 63 |
| | `OrderCreationIntegrationTests#aUsersAnswerForADifferentUserIs503AndWritesNothing` | 1 | PASS | line 34 |
| | `OrderCreationIntegrationTests#aNegativePriceFromProductsIs503BeforeAnyReservationAndWritesNothing` | 1 | PASS | line 35 |
| | `DependencyTimeoutIntegrationTests#aStalledDependencyIs503WithinTheBoundAndLeavesNoRows` | 4 | PASS | lines 16-19 |

Paths of the test classes are under `order/src/test/java/ec/edu/espe/order/`.
