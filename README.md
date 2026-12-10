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
- Seeding is automatic: the `users-seed` service creates the roles and demo
  accounts, and the products service loads the demo catalog on first start. Set
  `PRODUCT_ENABLE_SEED=false` to skip the catalog.
- Tear down and delete all data with:

  ```bash
  docker compose --env-file .env.example down -v
  ```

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
- Login throttle: the users service allows 5 logins per minute per IP and then
  blocks that IP for 60 seconds. The last folder of the collection triggers this
  on purpose, so wait about a minute before running it or the e2e suite again.
- Stock websocket: connect to `ws://localhost:8088/ws/stock` and, within 5
  seconds, send `{"type":"auth","token":"<access token>"}`. The server answers
  `{"type":"auth.ok"}` and then pushes a `stock.updated` event whenever an order
  changes stock. A connection that does not authenticate in time, or that comes
  from an origin outside `WS_ALLOWED_ORIGINS`, is closed with code 1008. Postman
  collections cannot hold websocket requests, so open one by hand; see the
  collection description.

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
starts the compose stack and runs the seed check, the `order_db` privilege check,
the e2e suite and the Postman collection.

## Documentation

- [docs/contracts.md](docs/contracts.md): frozen API and data contracts.
- [docs/threat-model.md](docs/threat-model.md): STRIDE threat model, with the
  source location and test of each control.
- [docs/postman/](docs/postman/): the demo collection.
