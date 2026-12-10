# SecureShop

SecureShop is a small e-commerce backend with a web front end. Three services sit
behind a single Traefik gateway, and each service owns its own database.

```
                        +----------------------------+
 browser / scripts ---> | gateway (Traefik) :8088    |  forward auth, rate limit,
                        +----------------------------+  body cap, security headers
                          |        |        |      |
                          v        v        v      v
                     frontend    users   products  orders
                     (Next.js)  (NestJS) (FastAPI) (Spring Boot)
                                   |        |         |
                               users_db  product_db  order_db
                              (Postgres) (Postgres)  (MySQL)
```

| Component | Technology | Role |
|-----------|------------|------|
| `api-gateway` | Traefik | Only published port (`127.0.0.1:8088`); authenticates `/api` calls through the users service |
| `ms-users-nestjs` | NestJS | Authentication, users, roles, menus |
| `product-service` | FastAPI | Catalog, stock reservations, stock websocket `/ws/stock` |
| `order` | Spring Boot | Orders, status workflow, `order_db` managed by Flyway |
| `sakai-react` | Next.js | Web UI |
| `e2e` | Node test runner | End-to-end acceptance scenario against the running stack |

Internal `/internal/v1/*` endpoints are never routed by the gateway.

## Team

| Member | Contributions |
|--------|---------------|
| Mateo Jarén García Galarza | Orders microservice: order API, roles and ownership rules, input validation, server-side prices and totals, stock reservation client. `order_db`: Flyway migrations, constraints, triggers, stored procedures, migration and runtime accounts. Correlation ids and audit log in orders. Orders seed. Orders tests: integration, rollback and database state after rejected requests. |
| Carlos Campoverde | STRIDE threat model and CWE mapping. API gateway: Traefik routes, forward auth, rate limit, body limit, security headers. Users service controls: `CLIENTE`/`OPERADOR` exclusivity, login throttling, request id. Products service: stock reservations, stock movements and the stock websocket. End-to-end acceptance suite, Postman collection and CI workflow. Documentation and test evidence. |

## Prerequisites

- Docker with Compose v2 (`docker compose`).
- Node.js 24 and `npm`, only if you want to run the Nx tasks (tests, e2e). The
  stack itself needs nothing but Docker.

## Start the stack

```bash
docker compose --env-file .env.example up -d --build --wait
```

The gateway is then available at <http://localhost:8088> (UI and API).

- `.env.example` holds demo-only secrets so the command works on a clean
  machine. Do not reuse them anywhere else.
- For any other use, copy it and change every secret before starting:

  ```bash
  cp .env.example .env
  # edit .env, then:
  docker compose up -d --build --wait
  ```

  At a minimum replace `JWT_SECRET`, `USERS_SERVICE_TOKEN`,
  `PRODUCTS_SERVICE_TOKEN`, `ORDER_DB_MIGRATOR_PASSWORD` and the database
  passwords (`USERS_DB_PASSWORD`, `PRODUCT_DB_PASSWORD`, `ORDER_DB_PASSWORD`,
  `ORDER_DB_ROOT_PASSWORD`).
- Seeding is automatic, see [Seed data and execution order](#seed-data-and-execution-order).
- Tear down and delete all data with:

  ```bash
  docker compose --env-file .env.example down -v
  ```

If the build hangs at the end of a service image on Docker Desktop, the default
builder is the cause. Create an isolated BuildKit builder once and run the same
command through it:

```bash
docker buildx create --name isolated --driver docker-container
BUILDX_BUILDER=isolated docker compose --env-file .env.example up -d --build --wait
```


## Seed data and execution order

Three seeds run on `up`, in this order. Each one uses the real services, so the
data respects every rule, constraint and trigger of the system.

| Order | Seed | What it creates |
|-------|------|-----------------|
| 1 | `users-seed` (one-shot compose service) | The `CLIENTE` role and the five demo accounts listed below. Idempotent, safe on every start |
| 2 | Products service, on first start | Five catalog products, loaded when `PRODUCT_ENABLE_SEED` is not `false` |
| 3 | `orders-seed` (one-shot compose service, `order/seed/seed-orders.mjs`) | Four sample orders, created through the public API once the gateway and the orders service are healthy |

The catalog (`product-service/app/db/seed.py`):

| SKU | Name | Price | Initial stock |
|-----|------|-------|---------------|
| `PROD-001` | Laptop Lenovo ThinkPad | 1200.00 | 10 |
| `PROD-002` | Mouse Inalámbrico | 25.90 | 50 |
| `PROD-003` | Teclado Mecánico | 65.00 | 30 |
| `PROD-004` | Router WiFi 6 | 95.50 | 20 |
| `PROD-005` | SSD 1TB | 89.99 | 25 |

The sample orders. The owner creates each one, then `amendoza` (`OPERADOR`)
applies the status changes, so the stock movements and the status history rows
come from the real workflow. `PROD-001` is left untouched on purpose.

| Owner | Items | Final status | Observations |
|-------|-------|--------------|--------------|
| `cvega` | `PROD-002` x2, `PROD-003` x1 (total 116.80) | `CONFIRMED` | `Seed: peripherals bundle, confirmed` |
| `cvega` | `PROD-005` x1 (total 89.99) | `PENDING` | `Seed: storage upgrade, awaiting confirmation` |
| `mgomez` | `PROD-004` x1, `PROD-002` x1 (total 121.40) | `COMPLETED` | `Seed: network and mouse, delivered` |
| `mgomez` | `PROD-003` x2 (total 130.00) | `CANCELLED` (its stock is released) | `Seed: keyboard, cancelled by the customer request` |

`orders-seed` stays idle after seeding, with a healthy check, so that
`up --wait` returns only once the sample orders exist and fails if the seed
fails. It logs in straight against the users service on the internal network,
so it spends none of the gateway login budget described under
[Run the demo](#run-the-demo).

Skip a seed by setting its variable before starting the stack:

```bash
ORDERS_ENABLE_SEED=false PRODUCT_ENABLE_SEED=false \
  docker compose --env-file .env.example up -d --build --wait
```

Without the catalog there is nothing to order, so `PRODUCT_ENABLE_SEED=false`
normally goes together with `ORDERS_ENABLE_SEED=false`.

From an empty database (all volumes deleted), run the two commands below. The
seeds then run in the order of the table above:

```bash
docker compose --env-file .env.example down -v
docker compose --env-file .env.example up -d --build --wait
```

Re-run the orders seed safely at any time. It lists all orders as `amendoza`
and, if any observation starts with `Seed:`, changes nothing:

```bash
docker compose --env-file .env.example run --rm --no-deps orders-seed node /seed/seed-orders.mjs
```

The output ends with `seed orders already exist: nothing to do`. Check the
seeded data across the three databases with
`COMPOSE_ENV_FILE=.env.example scripts/verify-seed.sh` (set `SKIP_ORDERS_CHECK=1`
for a stack started with `ORDERS_ENABLE_SEED=false`).

## Demo accounts

All accounts share the password `ClaveSegura2026!` (demo only, see A-01 in the
threat model).

| Username | Role |
|----------|------|
| `jperez` | `ADMIN` |
| `amendoza` | `OPERADOR` |
| `cvega` | `CLIENTE` |
| `mgomez` | `CLIENTE` |
| `lcastro` | `CLIENTE` |

A user can never hold `CLIENTE` and `OPERADOR` at the same time. `ADMIN` manages
users and the catalog, `CLIENTE` creates orders, `OPERADOR` changes order status.

## Run the demo

- Postman collection: `docs/postman/secure-shop.postman_collection.json`. Import
  it in Postman and run the whole collection in order with the Collection Runner,
  or from the command line:

  ```bash
  npx --yes newman@6 run docs/postman/secure-shop.postman_collection.json \
    --env-var baseUrl=http://localhost:8088
  ```

  Every run creates a new client, so it can be repeated.
- Login throttle: the users service allows 5 login requests per minute per
  client address and then blocks that address for 60 seconds. The address is the
  one the gateway reports (`TRUST_PROXY=1`), so clients with different addresses
  have separate budgets and a spoofed `X-Forwarded-For` does not escape a block.
  The last folder of the collection triggers the block on purpose, so wait about
  a minute before running it or the e2e suite again.
- Stock websocket: connect to `ws://localhost:8088/ws/stock` and, within 5
  seconds, send `{"type":"auth","token":"<access token>"}`. The server answers
  `{"type":"auth.ok"}` and then pushes a `stock.updated` event whenever an order
  changes stock. A connection that does not authenticate in time, or that comes
  from an origin outside `WS_ALLOWED_ORIGINS`, is closed with code 1008. Postman
  collections cannot hold websocket requests, so open one by hand; see the
  collection description.

## Orders API examples

Real requests and responses from a running stack, through the gateway at
`http://localhost:8088`. Tokens are redacted and long responses are trimmed. The
raw captures, with the full responses, are in
[docs/evidence/orders-api-examples.txt](docs/evidence/orders-api-examples.txt).
The full contract is in [docs/contracts.md](docs/contracts.md) (section 6).

Every request except login sends `Authorization: Bearer <access token>`.
Amounts are JSON numbers. Error bodies use `status`, `error`, `message`, `path`
and `timestamp`; the `message` text is in Spanish.

Login: `POST /api/v1/auth/login`, body `{"identifier":"cvega","password":"<demo password>"}`.
Status 200:

```json
{
  "accessToken": "<redacted>",
  "tokenType": "Bearer",
  "expiresIn": 900,
  "user": { "id": "c52331cd-0a5f-4e7a-9a94-c9d9f2d4fe27", "username": "cvega", "email": "cvega@example.com", "roles": ["CLIENTE"] }
}
```

Create an order as `CLIENTE`: `POST /api/v1/orders`. The owner, prices and
totals come from the server.

```json
{ "observations": "Evidence example", "items": [ { "productId": "1184f7c1-9d27-47b5-91f1-b0fc56e9b68c", "quantity": 2 } ] }
```

Status 201:

```json
{
  "id": "3f13901e-d579-4cb3-b750-aa2327045ec3",
  "userId": "c52331cd-0a5f-4e7a-9a94-c9d9f2d4fe27",
  "status": "PENDING",
  "observations": "Evidence example",
  "total": 51.8,
  "version": 0,
  "items": [
    { "productSku": "PROD-002", "productName": "Mouse Inalámbrico", "quantity": 2, "unitPrice": 25.9, "subtotal": 51.8, "...": "..." }
  ],
  "createdAt": "2026-12-10T15:32:05.775604384Z",
  "updatedAt": "2026-12-10T15:32:05.896522551Z"
}
```

List own orders as `CLIENTE`: `GET /api/v1/orders?size=2`. Status 200, a Spring
page (a `CLIENTE` sees only own orders; `OPERADOR` and `ADMIN` see all):

```json
{
  "content": [ { "id": "3f13901e-d579-4cb3-b750-aa2327045ec3", "status": "PENDING", "total": 51.8, "...": "..." },
               { "id": "5ed35d79-2144-4855-80ee-21268f24a627", "status": "PENDING", "total": 89.99, "...": "..." } ],
  "number": 0, "size": 2, "numberOfElements": 2,
  "totalElements": 3, "totalPages": 2, "first": true, "last": false, "empty": false
}
```

Read one order: `GET /api/v1/orders/3f13901e-d579-4cb3-b750-aa2327045ec3`. Status 200,
the same order object as the 201 response above.

Change the status as `OPERADOR` (`amendoza`):
`PATCH /api/v1/orders/3f13901e-d579-4cb3-b750-aa2327045ec3/status`, body
`{"status":"CONFIRMED"}`. Status 200:

```json
{ "id": "3f13901e-d579-4cb3-b750-aa2327045ec3", "status": "CONFIRMED", "version": 1, "total": 51.8, "...": "..." }
```

Error cases:

| Request | Status | Response (trimmed) |
|---------|--------|--------------------|
| `GET /api/v1/orders?size=1` without a token | 401 | `{"statusCode":401,"message":"Unauthorized","path":"/api/v1/auth/me", ...}` (answered by the users service through the gateway forward auth) |
| `POST /api/v1/orders` as `ADMIN`, body `{"items":[{"productId":"1184f7c1-9d27-47b5-91f1-b0fc56e9b68c","quantity":1}]}` | 403 | `{"status":403,"error":"Forbidden","message":"Acceso denegado","path":"/api/v1/orders", ...}` |
| `POST /api/v1/orders` as `CLIENTE`, body `{"items":[{"productId":"1184f7c1-9d27-47b5-91f1-b0fc56e9b68c","quantity":1,"unitPrice":0.01}]}` | 400 | `{"status":400,"error":"Bad Request","message":"JSON, tipo de dato o UUID inválido","path":"/api/v1/orders", ...}` |
| `POST /api/v1/orders` as `CLIENTE`, body `{"userId":"00000000-0000-0000-0000-000000000001","items":[ ... ]}` | 400 | the same 400 body: unknown properties such as `userId` are rejected |
| `POST /api/v1/orders` as `CLIENTE`, body `{"items":[{"productId":"00000000-0000-0000-0000-0000000000aa","quantity":1}]}` | 422 | `{"status":422,"error":"Unprocessable Entity","code":"PRODUCT_UNAVAILABLE","productIds":["00000000-0000-0000-0000-0000000000aa"], ...}` |
| `PATCH /api/v1/orders/3f13901e-d579-4cb3-b750-aa2327045ec3/status` as `OPERADOR`, body `{"status":"PENDING"}` on a `CONFIRMED` order | 409 | `{"status":409,"error":"Conflict","message":"Transición de estado no permitida", ...}` |
| `GET /api/v1/orders/f992f0ce-aad1-4355-a150-8c4c0b2a79dd` as `CLIENTE`, an order of another client | 404 | `{"status":404,"error":"Not Found","message":"Orden no encontrada", ...}` |

The ids above come from one run; yours will differ. List the catalog with
`GET /api/v1/products/` to get product ids.

## Nx tasks

Nx orchestrates the tests of every project. Install the workspace once:

```bash
npm ci
```

| Project | Directory | Targets |
|---------|-----------|---------|
| `users` | `ms-users-nestjs` | `build`, `lint`, `test` |
| `products` | `product-service` | `test` (needs `uv`) |
| `orders` | `order` | `build`, `test` (needs Java 21 and Docker for Testcontainers) |
| `gateway` | `api-gateway` | `test` (builds the gateway and stub backends with Docker) |
| `frontend` | `sakai-react` | `build`, `lint` |
| `e2e` | `e2e` | `e2e` (needs the stack running) |

```bash
npx nx run-many -t test       # tests of every project (same as: npm test)
npx nx affected -t test       # only projects affected against the default base branch
npx nx run e2e:e2e            # acceptance scenario against http://127.0.0.1:8088
```

Point the e2e suite at another gateway with `E2E_BASE_URL`, for example
`E2E_BASE_URL=http://127.0.0.1:18088 npx nx run e2e:e2e`. Run a single project
with `npx nx run <project>:<target>`, for example `npx nx run orders:test`.

Continuous integration (`.github/workflows/ci.yml`) runs the affected tests, then
starts the compose stack and runs the seed check, the login throttle check, the
`order_db` privilege check, the e2e suite and the Postman collection.

## Tests and evidence

- [docs/testing.md](docs/testing.md) explains how to run every suite and which
  tests cover the cases the assignment requires (a valid creation, a rejection
  for lack of authorization, a rejection for invalid data, a database
  constraint applied directly, the rollback of a transaction after a failure
  and the database state after each rejected operation).
- [docs/evidence/README.md](docs/evidence/README.md) holds the outputs of a full
  run from a clean stack (environment, per-suite results, live checks, e2e,
  Postman) and maps each required case to its test and to the line where it
  passes.
- [docs/threat-model.md](docs/threat-model.md) is the threat model: a STRIDE
  matrix in Markdown with CWE mapping, and for each threat the control, its
  location in the code or database and the test that proves it.

## Documentation

- [docs/contracts.md](docs/contracts.md): frozen API and data contracts.
- [docs/threat-model.md](docs/threat-model.md): STRIDE threat model, with the
  source location and test of each control.
- [docs/testing.md](docs/testing.md): how to run the tests and the required cases.
- [docs/evidence/](docs/evidence/): test and acceptance evidence.
- [docs/postman/](docs/postman/): the demo collection.
