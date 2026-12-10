# Testing

How to run every test suite of SecureShop and which tests cover the cases the
assignment requires. Test names are written as `Class#method` for the orders
service (Java, under `order/src/test/java/ec/edu/espe/order/`).

## 1. Prerequisites

- Node.js 24 and `npm`, to run the Nx tasks. Install the workspace once with
  `npm ci` at the repository root, and the users service with
  `npm ci --prefix ms-users-nestjs`.
- Java 21 for the orders service (the Maven wrapper `order/mvnw` is included).
- `uv` for the products service tests.
- Docker. The orders, users and products test suites start their databases with
  Testcontainers, the gateway suite builds containers, and the end-to-end checks
  need the whole stack.

## 2. Suites

All unit and integration suites are Nx targets named `test`
(`nx.json`, `*/project.json`).

| Suite | Project | Command (repository root) | What it runs |
|-------|---------|---------------------------|--------------|
| Orders | `orders` | `npx nx run orders:test` | `./mvnw -B verify` in `order/`: unit and integration tests against a real MySQL container, plus the Maven Enforcer rule that bans debug tooling |
| Products | `products` | `npx nx run products:test` | `pytest -q` in `product-service/` through `uv`, against a PostgreSQL container |
| Users | `users` | `npx nx run users:test` | `npm test` (Vitest unit tests) and then `npm run test:e2e` (Vitest against a PostgreSQL container) in `ms-users-nestjs/` |
| Gateway | `gateway` | `npx nx run gateway:test` | `bash test/run.sh` in `api-gateway/`: builds the real gateway with stub backends and asserts routing, forward auth, headers, body limit, rate limit and websocket routing (`api-gateway/test/cases/*.sh`) |
| Every suite above | all | `npm test` or `npx nx run-many -t test` | All `test` targets |
| Only what changed | all | `npx nx affected -t test` | The `test` targets of the projects affected against `main`; this is what CI runs |

To run one orders test class directly, use the Maven wrapper from `order/`, for
example `./mvnw -B test -Dtest=OrderCreationRollbackIntegrationTests`.

The users service also has `npx nx run users:lint` (`oxlint`), which CI does not
run.

## 3. Checks against the running stack

These need the stack up:

```bash
docker compose --env-file .env.example up -d --build --wait
```

| Check | Command | What it proves |
|-------|---------|----------------|
| Seed | `scripts/verify-seed.sh http://localhost:8088` | The seeded admin can log in and the catalog is not empty |
| Database privileges | `COMPOSE_ENV_FILE=.env.example scripts/verify-order-db-privileges.sh` | `order_app` cannot drop or alter triggers, procedures, foreign keys or tables; triggers and foreign keys still fire for its writes; Flyway applied the migrations |
| End-to-end scenario | `npx nx run e2e:e2e` | `e2e/acceptance.test.mjs`, ten ordered steps through the gateway only (`E2E_BASE_URL` selects another gateway) |
| Postman collection | `npx --yes newman@6 run docs/postman/secure-shop.postman_collection.json --env-var baseUrl=http://localhost:8088` | Happy paths and abuse cases, including the login throttle |

The users service allows five login requests per minute per client address (the
one the gateway reports) and blocks that address for 60 seconds. Run the seed check, the e2e scenario and the Postman collection one
after the other and wait about a minute before the collection, as the CI
workflow does (`.github/workflows/ci.yml`, job `compose`).

Pull requests to `main` and pushes to `main` run the `test` job (affected
tests) and the `compose` job (seed, privileges, e2e, Postman and endpoint
checks).

## 4. The required test cases

| Requirement | Test | What it asserts |
|-------------|------|-----------------|
| A valid creation | `OrderCreationIntegrationTests#aFullCreationPersistsTheOrderItsItemsAndTheReferenceRows` | A `CLIENTE` creates an order with two products: 201, status `PENDING`, total 55.00; in `order_db` the order row belongs to the caller, there are two item rows, `ref_users` and `ref_products` hold the references, and the stock reservation carries the requested quantities under the order id. The same flow runs end to end in step 5 of `e2e/acceptance.test.mjs` |
| A rejection for lack of authorization | `OrderCreationRejectionIntegrationTests#aRequestWithoutATokenIs401AndWritesNothing` | 401 without a token, no reservation call, empty tables |
| | `OrderCreationRejectionIntegrationTests#aRoleThatMayNotCreateIs403AndWritesNothing` (`ADMIN`, `OPERADOR`) | 403, no reservation call, empty tables |
| | `OrderStatusIntegrationTests#anOperatorCannotChangeTheStatusOfAnOrderTheyOwn` | 403 on a status change of the operator's own order; status stays `PENDING` and no history row is written |
| A rejection for invalid data | `OrderCreationRejectionIntegrationTests#invalidDataIs400AndWritesNothing` (7 bodies: empty, no items, quantity 0, quantity -1, client-supplied price, unknown property, client-supplied `userId`) | 400, no reservation call, empty tables |
| | `OrderCreationRejectionIntegrationTests#anUnknownProductIs422AndWritesNothing`, `#insufficientStockIs409AndWritesNothing` | 422 for an unknown product and 409 for insufficient stock; empty tables |
| The direct application of a database constraint | `AmountInvariantsTests#subtotalThatIsNotPriceTimesQuantityIsRejected` | A direct SQL `INSERT` into `order_items` with a subtotal that is not price times quantity fails with MySQL error 3819 (CHECK constraint violated), bypassing the API |
| | `AmountInvariantsTests#negativeUnitPriceIsRejected`, `OrderStatusTransitionTests#forbiddenTransitionsAreRejected`, `OrderUserTriggersTests#orderForNonClientUserIsRejected`, `ReferenceTablesTests#orderForUnknownUserIsRejectedByForeignKey` | Direct SQL fails on a CHECK, on the status trigger (SQLSTATE 45000), on the user trigger and on a foreign key (error 1452) |
| The rollback of a transaction after a failure | `OrderCreationRollbackIntegrationTests#aFailureAfterTheOrderRowIsWrittenLeavesNoPartialOrder` | A trigger makes the item insert fail after the order row was written (a non-transactional probe table proves the order insert happened). The answer is a generic 500 without the internal message; `orders`, `order_items`, `order_status_history`, `ref_users` and `ref_products` are empty; the stock reserved for the order is released (two reservation calls, the second empty) |
| | `DependencyTimeoutIntegrationTests#aStalledReservationIsFollowedByAReleaseSoNoStockStaysHeld`, `OrderEditIntegrationTests#aDatabaseRejectionAfterTheReservationRestoresThePreviousQuantities` | The compensation of the stock reservation when a later step fails or times out |
| The final database state is verified after each rejected operation | `OrderCreationRejectionIntegrationTests` (all five test methods above) | Each rejection (401, 403, 400, 422, 409) ends with `assertNothingWasWritten`, which counts the rows of the five tables and expects zero |
| | `OrderStatusIntegrationTests#anInvalidTransitionIs409AndChangesNothing` (10 pairs), `OrderEditIntegrationTests#aQuantityBeyondTheStockIs409AndNothingChanges`, `OrderCreationIntegrationTests#aUsersAnswerForADifferentUserIs503AndWritesNothing`, `DependencyTimeoutIntegrationTests#aStalledDependencyIs503WithinTheBoundAndLeavesNoRows` | After the rejection the status, history, items or tables are read back and are unchanged |

The threat matrix in [threat-model.md](threat-model.md) lists, for each threat,
the tests that prove its control and the result each one expects.

## 5. Evidence

The outputs of the last full run of these suites are kept in `docs/evidence/`.
