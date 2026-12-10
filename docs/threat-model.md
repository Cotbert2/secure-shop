# SecureShop threat model (STRIDE + CWE)

This document applies STRIDE to the SecureShop monorepo, catalogs every threat
with a CWE weakness, and maps each threat to the control that removes it, the
planned commit that implements the control, and the test that proves it. The
controls implement the frozen design in [contracts.md](contracts.md); section
numbers below (for example "contracts 6") refer to that document.

The starting point is the code at the time of writing: the orders service has no
authentication or authorization, accepts `userId`, `unitPrice`, `productSku` and
`productName` from the request body, creates its schema with
`ddl-auto: update`, and ships `spring-boot-h2console` and
`spring-boot-devtools`; the users service lets `OPERADOR` read users, roles and
menus, and one seed account holds both `CLIENTE` and `OPERADOR`; the products
service lets `OPERADOR` write the catalog.

The front end is out of scope. Every control lives in the gateway, a backend
service or a database.

## 1. Scope

### 1.1 Components

| Component | Technology | Data store |
|-----------|------------|------------|
| API gateway | Traefik, file provider (`api-gateway/routes.yml`) | none |
| users service | NestJS | `users_db` (PostgreSQL) |
| products service | FastAPI, stock websocket `/ws/stock` | `product_db` (PostgreSQL) |
| orders service | Spring Boot | `order_db` (MySQL) |

All containers run on one compose network. Only the gateway publishes a port
(`127.0.0.1:8088`, plain HTTP). The model covers this compose stack; the
Render blueprint (`render.yaml`) deploys the services without the gateway and
is out of scope.

### 1.2 Assets

| Asset | Property that matters |
|-------|-----------------------|
| Orders and order items (owner, prices, totals, status) | Integrity, confidentiality |
| Product stock and prices in `product_db` | Integrity |
| User accounts and role assignments in `users_db` | Integrity; personal data confidentiality |
| Access tokens (JWT) and `JWT_SECRET` | Confidentiality |
| Service tokens (`USERS_SERVICE_TOKEN`, `PRODUCTS_SERVICE_TOKEN`) and database credentials | Confidentiality |
| Audit trails (`order_status_history`, `stock_movements`) | Integrity, non-repudiation |
| The order flow (create, edit, approve) | Availability |

### 1.3 Actors

| Actor | Trust | Allowed to |
|-------|-------|------------|
| Anonymous | None | Log in, reach public health checks and the UI |
| `CLIENTE` | Authenticated | Create orders for itself from catalog products; read and edit its own `PENDING` orders; watch stock |
| `OPERADOR` (recaudador) | Authenticated | Change order status, never on its own orders; read orders; nothing in the users service beyond authentication |
| `ADMIN` | Authenticated, privileged | Manage users, roles and catalog; read orders; cannot create orders or change their status |
| Internal service | Holds a service token | `orders` calls `users` and `products`; `products` calls `users` to resolve bearer tokens |

A user can never hold `CLIENTE` and `OPERADOR` at the same time (contracts 1).

### 1.4 Trust boundaries and data flow

The diagram groups components into four zones (Z1 to Z4). A trust boundary
(TB) is a crossing between zones, or between two services: each service is its
own trust domain even though all of them share the services zone.

| Boundary | Crossing | Authentication at the crossing |
|----------|----------|--------------------------------|
| TB-1 Client to gateway (Z1 to Z2) | Browser or script to `:8088` | Bearer JWT checked by gateway forward auth |
| TB-2 Gateway to services (Z2 to Z3) | Traefik to `users`, `products`, `orders` | Each service resolves the caller again through `/api/v1/auth/me` |
| TB-3 Service to service (inside Z3) | `orders` to `users` and `products`, `products` to `users` | `X-Service-Token` on `/internal/v1/*`; bearer passthrough on `/api/v1/auth/me` |
| TB-4 Service to database (Z3 to Z4) | Each service to its own database | Per-service database account |

```mermaid
flowchart LR
  subgraph Z1["Z1 Host and internet (untrusted)"]
    anon["Anonymous"]
    cli["CLIENTE"]
    op["OPERADOR (recaudador)"]
    adm["ADMIN"]
  end
  subgraph Z2["Z2 Edge"]
    gw["Traefik gateway :8088"]
  end
  subgraph Z3["Z3 Services on the compose network"]
    users["users service (NestJS)"]
    products["products service (FastAPI)"]
    orders["orders service (Spring Boot)"]
  end
  subgraph Z4["Z4 Databases"]
    udb[("users_db (PostgreSQL)")]
    pdb[("product_db (PostgreSQL)")]
    odb[("order_db (MySQL)")]
  end

  anon -->|"HTTP"| gw
  cli -->|"HTTP + Bearer JWT, websocket"| gw
  op -->|"HTTP + Bearer JWT"| gw
  adm -->|"HTTP + Bearer JWT"| gw

  gw -->|"forward auth: GET /api/v1/auth/me"| users
  gw -->|"/api/v1/auth, users, roles, ..."| users
  gw -->|"/api/v1/products, categories; /ws/stock"| products
  gw -->|"/api/v1/orders"| orders

  orders -->|"GET /api/v1/auth/me (Bearer)"| users
  orders -->|"/internal/v1/products, /internal/v1/stock/reservations (X-Service-Token)"| products
  products -->|"GET /api/v1/auth/me (REST and websocket auth)"| users
  products -.->|"stock.updated events"| gw

  users --> udb
  products --> pdb
  orders -->|"JDBC: stored procedures, FKs, triggers"| odb
```

`/internal/v1/*` paths are never routed by the gateway (contracts 2).

## 2. Risk method

Each threat gets a likelihood (L) and an impact (I) from 1 (Low) to 3 (High).
Likelihood is 3 when an anonymous user or any self-registered user (`CLIENTE`
is the default role) can trigger it on purpose with a crafted request; 2 when it
needs a privileged role (`OPERADOR` or `ADMIN`), a race, a victim's interaction
or a foothold on the compose network; 1 when it needs a compromised component,
host access or a non-default configuration. Impact is 3 for loss of integrity
of orders, stock or money (wrong owner, price, quantity, status or reference)
or for privilege escalation; 2 for exposure of other users' orders or personal
data, a single induced action, a dispute that the records cannot settle, or
loss of availability of the order flow; 1 for reconnaissance information or a
nuisance. Risk is L x I: 6 to 9 is High, 3 to 4 is Medium, 1 to 2 is Low. The
rating is the inherent risk before the control, so it also orders the
implementation work.

## 3. Threat table

Layer names where the control runs. When a threat lists more than one layer,
each layer enforces the rule on its own (defense in depth). `Location` is
filled with `file:line` by a later commit.

| ID | STRIDE | Threat | Abuse scenario | CWE | Control | Layer | Implemented by | Verified by | Risk | Location |
|----|--------|--------|----------------|-----|---------|-------|----------------|-------------|------|----------|
| T-01 | S | Anonymous use of the orders API | The orders service accepts every request without a token today, so anyone who reaches the gateway can create or list orders. | CWE-306: Missing Authentication for Critical Functionality | The gateway runs forward auth against `/api/v1/auth/me` on protected API routes. The orders service resolves the caller again through `/api/v1/auth/me` and fails closed: 401 when users rejects the token, 503 when users is unreachable (contracts 1). | Gateway, Backend | `feat(gateway): authenticate api requests at the edge with forward auth`<br>`feat(orders): authenticate requests through the users service` | Gateway test against stub backends: request without token gets 401 and never reaches the backend. Orders integration test with a stubbed users service: no token 401, users down 503. | High (L3 x I3) | TBD |
| T-02 | S | Forged calls to internal endpoints | From any container on the compose network, or through a gateway rule widened later, an attacker calls `PUT /internal/v1/stock/reservations/{orderId}` to drain or release stock, or enumerates accounts through `/internal/v1/users/{userId}`. | CWE-288: Authentication Bypass Using an Alternate Path or Channel | The gateway never routes `/internal/v1/*`. Each callee requires `X-Service-Token`, compares it in constant time, and returns 401 with a generic body when it is missing or wrong, or when no token is configured (contracts 2). | Gateway, Backend | `feat(gateway): keep internal service paths unexposed`<br>`feat(products): authenticate internal calls with a service token`<br>`feat(users): add service-authenticated user lookup` | Gateway test: `/internal/v1/...` through the gateway never reaches a backend. pytest and users e2e: missing, wrong and unconfigured token all return 401. | High (L2 x I3) | TBD |
| T-03 | S | Order placed in another user's name | A `CLIENTE` sends `"userId": "<victim uuid>"` in `POST /api/v1/orders`, which `CreateOrderRequest` accepts today, so the order is attributed to the victim. | CWE-639: Authorization Bypass Through User-Controlled Key | `userId` is removed from request bodies; the owner is the `userId` returned by `/auth/me`. Unknown JSON properties are rejected with 400 (contracts 6). | Backend | `feat(orders): take the order owner from the authenticated user` | Orders integration test: a body with `userId` gets 400; a created order is owned by the authenticated user. | High (L3 x I3) | TBD |
| T-04 | S | Hijacked or anonymous stock websocket | A malicious page opened by a logged-in user connects to `/ws/stock` with the victim's browser (cross-site websocket hijacking), or an anonymous script subscribes to the live stock feed. | CWE-1385: Missing Origin Validation in WebSockets | The handshake is refused when `Origin` is present and not in `WS_ALLOWED_ORIGINS`. The client must send `{"type":"auth"}` with its token within 5 seconds; it is validated through `/auth/me`, otherwise the socket closes with 1008. Tokens never travel in the URL. The gateway routes only `/ws/stock` (contracts 5). | Gateway, Backend | `feat(products): add authenticated stock websocket`<br>`feat(gateway): route stock websocket to products` | pytest websocket tests: foreign `Origin` refused; no auth message, late auth or bad token closed with 1008; valid token gets `auth.ok`. Gateway test: upgrade on `/ws/stock` reaches products. | Medium (L3 x I1) | TBD |
| T-05 | T | Client-chosen prices, SKU and names | A `CLIENTE` posts `"unitPrice": "0.01"` for an expensive product, which `CreateOrderItemRequest` accepts today, and the order total follows. | CWE-472: External Control of Assumed-Immutable Web Parameter | Items accept only `productId` and `quantity`. SKU, name and unit price come from `GET /internal/v1/products`; totals are computed by the server. | Backend | `feat(orders): price items from the product service`<br>`feat(products): add internal product lookup for order pricing` | Orders integration test with stubbed products: a body with `unitPrice` gets 400 and the stored price equals the catalog price. pytest for the lookup (unknown ids absent, soft-deleted reported inactive). | High (L3 x I3) | TBD |
| T-06 | T | Order references a user or product that does not exist or was withdrawn | A `CLIENTE` orders a random UUID or a soft-deleted product, or an order is stored for an owner that was deleted, leaving `order_db` rows that point to nothing. | CWE-348: Use of Less Trusted Source | API: the owner comes from `/auth/me` and products from the internal lookup; products absent from the lookup or reported `active: false` are rejected before anything is stored. Only then `sp_register_user_ref` and `sp_register_product_ref` upsert `ref_users` and `ref_products`. Database: foreign keys `orders.user_id` to `ref_users` and `order_items.product_id` to `ref_products`; `BEFORE INSERT ON orders` requires an active client and `BEFORE INSERT/UPDATE ON order_items` an active product, otherwise `SIGNAL SQLSTATE '45000'` (contracts 7). | Backend, Database | `feat(orders): register references before persisting an order`<br>`feat(products): add internal product lookup for order pricing`<br>`feat(orders): add user and product reference tables with foreign keys`<br>`feat(orders): register references through stored procedures`<br>`feat(orders): reject orders for inactive or non-client users in the database`<br>`feat(orders): reject order items for inactive products in the database` | API: orders integration test, an unknown or inactive product is rejected and nothing is persisted. Database: direct SQL against the MySQL test container, bypassing the API: insert with an unregistered id fails on the foreign key; insert for an inactive user or product fails with SQLSTATE 45000. | High (L3 x I3) | TBD |
| T-07 | T | Order workflow bypass | A `CLIENTE` edits or deletes an order after it was `CONFIRMED`, or an `OPERADOR` moves a `CANCELLED` order back to `CONFIRMED` after its stock was released. | CWE-841: Improper Enforcement of Behavioral Workflow | Server-side state machine: `PENDING` to `CONFIRMED` or `CANCELLED`, `CONFIRMED` to `COMPLETED` or `CANCELLED`; any other transition gets 409. Replace, item edits and soft delete are accepted only while the order is `PENDING` (contracts 6). | Backend | `feat(orders): let operators move orders through valid status transitions`<br>`feat(orders): edit pending order items and resync stock`<br>`feat(orders): soft delete pending orders and release stock` | Orders integration test: parameterized matrix over every (from, to) pair; edit and delete on a non-`PENDING` order are rejected. | High (L3 x I3) | TBD |
| T-08 | T | Overselling through concurrent orders | Two clients order the last unit at the same time; a read-then-write stock check lets both pass and stock goes negative. | CWE-367: Time-of-check Time-of-use (TOCTOU) Race Condition | Every delta of a reservation is applied in one database transaction with a conditional update (`stock = stock - :delta WHERE stock >= :delta`); either every delta applies or none (409 `INSUFFICIENT_STOCK`). `CHECK (stock >= 0)` on `products` is the last line. The orders service reserves before persisting the order (contracts 4.2, 7). | Backend, Database | `feat(products): reserve stock for an order in a single transaction`<br>`feat(orders): reserve stock on creation and compensate on failure` | pytest with a Postgres container: concurrent reservations for the last unit, exactly one succeeds. Direct SQL: an update that would make stock negative is rejected by the CHECK. | High (L2 x I3) | TBD |
| T-09 | T | Edited order not reflected in product stock | A `CLIENTE` raises a quantity from 1 to 50 or adds items to a `PENDING` order; the order now holds units that were never decremented in `product_db`, or removed units never return. | CWE-1284: Improper Validation of Specified Quantity in Input | Every edit (replace, add, change quantity, remove item) sends the full desired item set to `PUT /internal/v1/stock/reservations/{orderId}`. Products computes the per-product delta, checks it against real stock, applies all deltas or none (409), and broadcasts `stock.updated` after commit. The order change is kept only when the reservation succeeds. | Backend | `feat(orders): edit pending order items and resync stock`<br>`feat(products): adjust and release stock reservations`<br>`feat(products): broadcast stock changes after reservations` | Orders integration test with stubbed products: the reservation body after each edit matches the new item set. pytest: increase, decrease and idempotent repeat. e2e acceptance scenario: a websocket client sees stock drop after creation and again after a quantity increase. | High (L3 x I3) | TBD |
| T-10 | T | Clickjacking and content sniffing | A third-party site frames the SecureShop UI served through the gateway and tricks a logged-in `OPERADOR` into clicking a status change; responses without `nosniff` can be interpreted as active content. | CWE-1021: Improper Restriction of Rendered UI Layers or Frames | A Traefik headers middleware on every router sets security headers, such as framing denial (`X-Frame-Options: DENY` or CSP `frame-ancestors 'none'`), `X-Content-Type-Options: nosniff` and a restrictive `Referrer-Policy`. | Gateway | `feat(gateway): add security headers to every response` | Gateway test: every route (API, UI, health) returns the headers. | Medium (L2 x I2) | TBD |
| T-11 | R | Disputed order status change | An `OPERADOR` confirms or cancels an order and later denies it, or someone with database access changes `orders.status` and no trace remains. | CWE-778: Insufficient Logging | `orders.updated_by` holds the acting user. An `AFTER UPDATE ON orders` trigger writes `order_status_history(order_id, from_status, to_status, changed_by, changed_at)` whenever the status changes, including writes that bypass the API (contracts 7). | Database | `feat(orders): log status changes with a database trigger`<br>`feat(orders): let operators move orders through valid status transitions` | Direct SQL against the MySQL test container: a status update inserts exactly one history row. Orders integration test: `PATCH /status` records the operator in `changed_by`. | Medium (L2 x I2) | TBD |
| T-12 | R | Unattributable stock changes | Stock for a product drops by 30 and nobody can tell which order took it or whether a release was applied twice. | CWE-778: Insufficient Logging | Every applied delta writes `stock_movements(product_id, order_id, delta, stock_after, created_at)` in the same transaction as the stock change (contracts 7). | Backend, Database | `feat(products): record stock movements for audit` | pytest with a Postgres container: one movement row per applied delta; none on 409, 422 or an idempotent repeat. | Medium (L2 x I2) | TBD |
| T-13 | I | Reading other clients' orders | A `CLIENTE` iterates `GET /api/v1/orders/{id}` or calls `GET /api/v1/orders`, which returns every order today, and sees other clients' purchases and totals. | CWE-639: Authorization Bypass Through User-Controlled Key | For `CLIENTE`, listings are filtered by owner and `GET /{id}` returns 404 when the caller is not the owner, so the response does not reveal that the order exists. `OPERADOR` and `ADMIN` read all orders (contracts 6). | Backend | `feat(orders): scope order reads to the owner for clients` | Orders integration test: client B gets 404 on client A's order and only its own orders in the listing. | High (L3 x I2) | TBD |
| T-14 | I | Internal details in error responses | A malformed request or a database failure returns a stack trace, SQL text or class names that help an attacker map the schema. | CWE-209: Generation of Error Message Containing Sensitive Information | A catch-all handler returns `{status, error, message, path, timestamp}` with a generic message for every unexpected exception; details are logged on the server only (contracts 6). | Backend | `fix(orders): return generic messages for unexpected errors` | Orders integration test that forces an unexpected exception: the 500 body has the generic message and no exception class, SQL or stack trace. | Medium (L3 x I1) | TBD |
| T-15 | D | Request flooding and oversized payloads | A script sends thousands of requests per second, multi-megabyte JSON bodies, or `?size=100000` on order listings, exhausting threads, memory and database connections. | CWE-770: Allocation of Resources Without Limits or Throttling | Gateway rate limit on API routes and a request body size cap; the orders service caps page size at 50 (contracts 6). | Gateway, Backend | `feat(gateway): rate limit api routes`<br>`feat(gateway): cap request body size`<br>`fix(orders): cap page size on order listings` | Gateway test: a burst above the limit gets 429 and a body above the cap gets 413. Orders integration test: `size=1000` returns at most 50 items. | High (L3 x I2) | TBD |
| T-16 | D | Stock locked by dead orders | Orders that are cancelled, soft-deleted, or fail to persist after reserving keep their reservation, so units disappear from sale permanently; a `CLIENTE` can drain a product by creating and deleting pending orders in a loop. | CWE-772: Missing Release of Resource after Effective Lifetime | `CANCELLED` and soft delete send an empty reservation, which releases everything the order holds. When persisting a new order fails after the reservation, the orders service compensates by releasing it. Releases are always accepted, even for inactive products (contracts 4.2, 6). | Backend | `feat(orders): release stock when an order is cancelled`<br>`feat(orders): soft delete pending orders and release stock`<br>`feat(orders): reserve stock on creation and compensate on failure`<br>`feat(products): adjust and release stock reservations` | Orders integration test: an empty reservation is sent on cancel, on soft delete and after a forced persistence failure. pytest: releasing an inactive product is accepted. e2e acceptance scenario: stock returns to its previous value after a cancel. | High (L3 x I3) | TBD |
| T-17 | E | Wrong role performs an order action | `ADMIN` or `OPERADOR` creates an order, which the brief forbids, or a `CLIENTE` sets its own order to `COMPLETED`; the orders API checks no role today. | CWE-862: Missing Authorization | Role matrix from contracts 6: only `CLIENTE` creates and edits (own, `PENDING`); only `OPERADOR` changes status; others get 403. The `BEFORE INSERT ON orders` trigger rejects an owner that is not an active client, even if the API check is bypassed. | Backend, Database | `feat(orders): allow only clients to create orders`<br>`feat(orders): let operators move orders through valid status transitions`<br>`feat(orders): reject orders for inactive or non-client users in the database` | Orders integration test over the full role by endpoint matrix. Direct SQL against the MySQL test container: insert of an order for a `ref_users` row with `is_client = false` fails with SQLSTATE 45000. | High (L3 x I3) | TBD |
| T-18 | E | One person both creates and approves an order | The seed account `cvega` holds `CLIENTE` and `OPERADOR`, so the same person creates an order and confirms it. A former `CLIENTE` later switched to `OPERADOR` confirms orders they placed before the change. | CWE-266: Incorrect Privilege Assignment | Seed accounts get one of the two roles each. The users API rejects granting `CLIENTE` to an `OPERADOR` and the reverse. A trigger on `user_roles` raises `check_violation` for any write path. The orders service rejects a status change when the operator owns the order, which covers role changes over time that exclusivity alone does not. | Backend, Database | `fix(users): split client and operator roles across seed accounts`<br>`feat(users): reject granting client and operator roles to the same user`<br>`feat(users): enforce client and operator exclusivity with a database trigger`<br>`feat(orders): block operators from changing their own orders` | Users unit and Postgres e2e tests: the second role is rejected by the API; a direct SQL insert into `user_roles` fails with `check_violation`; the seed has no dual-role account. Orders integration test: a status change by an operator on its own order is rejected. | High (L2 x I3) | TBD |
| T-19 | E | OPERADOR acts outside order collection | An `OPERADOR` lists users with their personal data, reads roles and menus in the users service, or edits catalog prices in products, although the brief limits it to changing order status. | CWE-863: Incorrect Authorization | Users: `OPERADOR` keeps only the authentication endpoints. Products: catalog writes require `ADMIN`. | Backend | `fix(users): limit operator to authentication endpoints`<br>`fix(products): restrict catalog writes to admin` | Users e2e: an operator token gets 403 on users, roles, user-roles, modules and menus endpoints. pytest: an operator gets 403 on product and category writes. | High (L2 x I3) | TBD |
| T-20 | E | Debug tooling in the orders build | `spring-boot-h2console` and the H2 driver are packaged in the image's jar; the console is off by default, but one property (`SPRING_H2_CONSOLE_ENABLED=true`) or a `spring-boot:run` session with `spring-boot-devtools`, which turns it on by default, exposes a web console that accepts arbitrary JDBC URLs, a known path to code execution. | CWE-489: Active Debug Code | The H2 console and devtools are removed from the runtime dependencies, so no property can switch the console on. | Backend | `build(orders): remove h2 console and devtools from runtime` | Orders build check: the packaged jar contains neither artifact. Orders integration test: `/h2-console` is not served even with the property set. | Medium (L1 x I3) | TBD |
| T-21 | E | Runtime database account can rewrite the schema | The orders service runs `ddl-auto: update` with an account that holds every privilege on `order_db`; a SQL injection or a compromised orders container can drop the foreign keys and triggers of T-06, T-11 and T-17 and silently disable the database-layer controls. | CWE-250: Execution with Unnecessary Privileges | Flyway owns the schema (tables, foreign keys, procedures, triggers) and Hibernate runs with `ddl-auto: validate`, so the application no longer changes the schema and refuses to start on drift. The optional infra commit runs migrations with a DDL account and gives the runtime account only DML and `EXECUTE`. | Database | `build(orders): manage schema with flyway and validate on startup`<br>`build(db): separate migration and runtime accounts for order_db` (optional) | Orders integration test: startup fails against a drifted schema. With the infra commit: direct SQL as the runtime account, `DROP TRIGGER` is denied. | Medium (L1 x I3) | TBD |

Note on T-21: Flyway with `validate` stops the application itself from altering
the schema but does not remove DDL rights from the runtime account. If the
optional infra commit is not delivered, the privilege part of T-21 moves to
section 5 as a deferred risk.

## 4. Coverage of the mandatory cases

| Case from the brief | Threats | Defense in depth |
|---------------------|---------|------------------|
| One user holding `CLIENTE` and `OPERADOR` approves its own order | T-18 | Users API + `users_db` trigger + orders own-order check |
| User and products of an order must exist, checked by API and database | T-06, T-17 | `/auth/me` and product lookup + reference tables filled by stored procedures, foreign keys and triggers in `order_db` |
| Every product in an edited order is decremented in the real product database | T-09, T-08, T-16 | Products reservation API + `CHECK (stock >= 0)` + `stock_movements` |
| `OPERADOR` only changes order status and does nothing in users | T-19, T-17, T-18 | Users and products role checks + orders role matrix |
| `CLIENTE` creates orders from catalog products; `ADMIN` cannot create orders | T-17, T-05, T-06 | Orders role matrix + catalog pricing + `BEFORE INSERT ON orders` trigger |
| Websocket shows that orders decrement stock | T-09, T-04 | Post-commit `stock.updated` events on an authenticated, origin-checked socket |

STRIDE totals: S 4, T 6, R 2, I 2, D 2, E 5 (21 threats).

## 5. Accepted or deferred risks

| ID | Risk | CWE | Decision and reason |
|----|------|-----|---------------------|
| A-01 | Every seed account shares one password hard-coded in `ms-users-nestjs/src/database/seed.ts`. | CWE-259: Use of Hard-coded Password | Accepted for local evaluation only. The seed exists so graders can log in with known accounts; a real deployment must not run it. |
| A-02 | Demo values for `JWT_SECRET`, service tokens and database passwords, if a demo `.env` is shipped for one-command start-up. `.env.example` holds placeholders today. `DEMO_ACCESS_CODE` is a reusable code for seed accounts. | CWE-798: Use of Hard-coded Credentials | Accepted for local evaluation only. CWE-798 is ALLOWED-WITH-REVIEW; reviewed: the set mixes a signing key, service tokens and passwords, so the parent fits it better than CWE-259 or CWE-321 alone. |
| A-03 | No TLS: the gateway entrypoint is plain HTTP on `127.0.0.1:8088`, and service-to-service and database traffic is cleartext on the compose network. | CWE-319: Cleartext Transmission of Sensitive Information | Accepted. The published port is bound to loopback and every hop stays on one host. Any deployment beyond the local machine needs TLS termination at Traefik first. |
| A-04 | Stock hoarding: a `CLIENTE` can keep units reserved in `PENDING` orders indefinitely; reservations do not expire and there is no per-client cap on pending orders. | CWE-770: Allocation of Resources Without Limits or Throttling | Deferred. The gateway rate limit (T-15) only slows it down. A reservation expiry job or a per-client limit would close it. |
| A-05 | Creation, item edits and soft delete of orders are not historized; only status changes and stock movements are. | CWE-778: Insufficient Logging | Deferred. T-11 and T-12 cover the disputes the brief cares about (approval and stock). |
| A-06 | Service tokens are static shared secrets with no rotation, and any holder of a token can impersonate its caller. | none | Accepted for the scope of the assignment; mutual TLS or short-lived signed tokens are the next step. |
| A-07 | Every API request depends on `users` (`/auth/me` from the gateway and again from the service); when users is down, orders and products fail closed with 503. | none | Accepted trade-off: availability is sacrificed so authentication never fails open. |

Login brute force (CWE-307: Improper Restriction of Excessive Authentication
Attempts) is already mitigated by the existing per-route throttling on the
users auth endpoints (`@nestjs/throttler`); the gateway rate limit of T-15 adds
an outer layer. It is outside this plan and therefore not in the table.

## Appendix A. CWE reference

Each entry was checked on 2026-12-10 against its page on cwe.mitre.org. The
mapping usage is the value in the page's "Vulnerability Mapping Notes" section.

| CWE | Name | Abstraction | Mapping usage | URL |
|-----|------|-------------|---------------|-----|
| CWE-209 | Generation of Error Message Containing Sensitive Information | Base | ALLOWED | https://cwe.mitre.org/data/definitions/209.html |
| CWE-250 | Execution with Unnecessary Privileges | Base | ALLOWED | https://cwe.mitre.org/data/definitions/250.html |
| CWE-259 | Use of Hard-coded Password | Variant | ALLOWED | https://cwe.mitre.org/data/definitions/259.html |
| CWE-266 | Incorrect Privilege Assignment | Base | ALLOWED | https://cwe.mitre.org/data/definitions/266.html |
| CWE-288 | Authentication Bypass Using an Alternate Path or Channel | Base | ALLOWED | https://cwe.mitre.org/data/definitions/288.html |
| CWE-306 | Missing Authentication for Critical Functionality | Base | ALLOWED | https://cwe.mitre.org/data/definitions/306.html |
| CWE-307 | Improper Restriction of Excessive Authentication Attempts | Base | ALLOWED | https://cwe.mitre.org/data/definitions/307.html |
| CWE-319 | Cleartext Transmission of Sensitive Information | Base | ALLOWED | https://cwe.mitre.org/data/definitions/319.html |
| CWE-348 | Use of Less Trusted Source | Base | ALLOWED | https://cwe.mitre.org/data/definitions/348.html |
| CWE-367 | Time-of-check Time-of-use (TOCTOU) Race Condition | Base | ALLOWED | https://cwe.mitre.org/data/definitions/367.html |
| CWE-472 | External Control of Assumed-Immutable Web Parameter | Base | ALLOWED | https://cwe.mitre.org/data/definitions/472.html |
| CWE-489 | Active Debug Code | Base | ALLOWED | https://cwe.mitre.org/data/definitions/489.html |
| CWE-639 | Authorization Bypass Through User-Controlled Key | Base | ALLOWED | https://cwe.mitre.org/data/definitions/639.html |
| CWE-770 | Allocation of Resources Without Limits or Throttling | Base | ALLOWED | https://cwe.mitre.org/data/definitions/770.html |
| CWE-772 | Missing Release of Resource after Effective Lifetime | Base | ALLOWED | https://cwe.mitre.org/data/definitions/772.html |
| CWE-778 | Insufficient Logging | Base | ALLOWED | https://cwe.mitre.org/data/definitions/778.html |
| CWE-798 | Use of Hard-coded Credentials | Base | ALLOWED-WITH-REVIEW | https://cwe.mitre.org/data/definitions/798.html |
| CWE-841 | Improper Enforcement of Behavioral Workflow | Class | ALLOWED | https://cwe.mitre.org/data/definitions/841.html |
| CWE-862 | Missing Authorization | Class | ALLOWED-WITH-REVIEW | https://cwe.mitre.org/data/definitions/862.html |
| CWE-863 | Incorrect Authorization | Class | ALLOWED-WITH-REVIEW | https://cwe.mitre.org/data/definitions/863.html |
| CWE-1021 | Improper Restriction of Rendered UI Layers or Frames | Base | ALLOWED | https://cwe.mitre.org/data/definitions/1021.html |
| CWE-1284 | Improper Validation of Specified Quantity in Input | Base | ALLOWED | https://cwe.mitre.org/data/definitions/1284.html |
| CWE-1385 | Missing Origin Validation in WebSockets | Variant | ALLOWED | https://cwe.mitre.org/data/definitions/1385.html |

Review notes for the entries that are not plain Base or Variant mappings:

- CWE-862 and CWE-863 (Class, ALLOWED-WITH-REVIEW): their Base children
  (for example CWE-639 and CWE-425) describe key-based or forced-browsing
  bypasses, not a role missing from an endpoint (T-17) or a role granted too
  much (T-19), so the Class is the most precise fit.
- CWE-841 (Class, ALLOWED): the page lists it as Class while its mapping
  rationale calls it Base; usage is ALLOWED either way. No child describes an
  order state machine.
- CWE-348 for T-06: no CWE targets "referenced entity must exist". The
  weakness is that the orders service accepts the client's, or its own,
  claim about a user or product instead of the owning service, which is the
  authoritative source. The description covers both an id that never existed
  and one that was soft-deleted.
- CWE-1284 for T-09: its scope explicitly includes specified quantities.
  Each edited quantity is input whose required property is "covered by real
  stock once the previous reservation is accounted for"; the products service
  validates that property per product delta and rejects the whole edit when it
  does not hold. The race between two such checks is CWE-367 (T-08).

## Appendix B. Rejected CWE candidates

| CWE | Why it was not used |
|-----|---------------------|
| CWE-20 Improper Input Validation | Mapping usage DISCOURAGED (Class); replaced by CWE-1284 and CWE-348. |
| CWE-200 Exposure of Sensitive Information to an Unauthorized Actor | DISCOURAGED; replaced by CWE-639 and CWE-209. |
| CWE-269 Improper Privilege Management | DISCOURAGED; replaced by CWE-266. |
| CWE-284 Improper Access Control | Pillar, DISCOURAGED. |
| CWE-285 Improper Authorization | DISCOURAGED; replaced by CWE-862 and CWE-863. |
| CWE-287 Improper Authentication | DISCOURAGED; replaced by CWE-306 and CWE-288. |
| CWE-345 Insufficient Verification of Data Authenticity | DISCOURAGED; replaced by CWE-348. |
| CWE-400 Uncontrolled Resource Consumption | DISCOURAGED; replaced by CWE-770. |
| CWE-613 Insufficient Session Expiration | Deprecated, PROHIBITED. |
| CWE-672 Operation on a Resource after Expiration or Release | Class, ALLOWED-WITH-REVIEW, and does not cover an id that never existed. |
| CWE-693 Protection Mechanism Failure | Pillar, DISCOURAGED; replaced by CWE-1021. |
| CWE-321 Use of Hard-coded Cryptographic Key | Variant, ALLOWED, but only `JWT_SECRET` is a key; A-02 is mostly service tokens and passwords, so the reviewed parent CWE-798 is used. |
