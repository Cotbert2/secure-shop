# SecureShop threat model (STRIDE + CWE)

This document applies STRIDE to the orders microservice of SecureShop. It
catalogs every threat with a CWE weakness and maps each one to the control that
removes it, the place in the code or in the database where that control lives,
and the test that proves it. The controls implement the frozen design in
[contracts.md](contracts.md); section numbers such as "contracts 6" refer to
that document.

Each scenario describes the attack and its impact against a service that lacks
the control. The controls are implemented in this repository, and the matrix in
section 3 points to them.

The model is written as prose and tables only. The front end is out of scope.
Every control lives in the gateway, a backend service or a database.


## 1. Scope

The subject is the orders service: it creates, edits, approves and reads orders,
reserves stock through the products service, resolves callers through the users
service and stores its data in `order_db`. Users and products are modelled
where they affect the order flow: authentication, the internal endpoints that
orders calls, role exclusivity, catalog write roles and the stock websocket.
Threats located in those services say so in the asset column of the matrix.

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

### 1.4 Entry points

The orders service listens on port 8080 of the compose network. The port is not
published to the host, so callers reach it either through the gateway or from
another container. The service does not trust the gateway: it authenticates
every request itself (see 1.5).

#### 1.4.1 Orders service

Defined in `order/src/main/java/ec/edu/espe/order/controller/OrderController.java`
and `order/src/main/java/ec/edu/espe/order/security/SecurityConfig.java`
(`securityFilterChain`).

| Method and path | Allowed roles | Authentication |
|-----------------|---------------|----------------|
| `POST /api/v1/orders` | `CLIENTE` | Bearer token, resolved through users |
| `GET /api/v1/orders` | `CLIENTE` (own orders), `OPERADOR`, `ADMIN` (all) | Bearer token, resolved through users |
| `GET /api/v1/orders/{id}` | `CLIENTE` (own order, 404 otherwise), `OPERADOR`, `ADMIN` | Bearer token, resolved through users |
| `PATCH /api/v1/orders/{id}/status` | `OPERADOR`, never on its own orders | Bearer token, resolved through users |
| `PUT /api/v1/orders/{id}` | `CLIENTE`, own order in `PENDING` | Bearer token, resolved through users |
| `POST /api/v1/orders/{id}/items` | `CLIENTE`, own order in `PENDING` | Bearer token, resolved through users |
| `PATCH /api/v1/orders/{id}/items/{itemId}` | `CLIENTE`, own order in `PENDING` | Bearer token, resolved through users |
| `DELETE /api/v1/orders/{id}/items/{itemId}` | `CLIENTE`, own order in `PENDING` | Bearer token, resolved through users |
| `DELETE /api/v1/orders/{id}` | `CLIENTE`, own order in `PENDING` | Bearer token, resolved through users |
| `GET /actuator/health` and `/actuator/health/**` | Anyone | None; no details are shown |

Any other path falls under `anyRequest().authenticated()`. Only the `health`
actuator endpoint is exposed (`management.endpoints.web.exposure.include` in
`order/src/main/resources/application.yaml`).

#### 1.4.2 Gateway routes

Defined in `api-gateway/routes.yml`; the entrypoint (`api-gateway/traefik.yml`,
`entryPoints.web`) applies the `security-headers` middleware to every response.
Every `/api` router also applies `api-csp`, `rate-limit` and `body-limit`. The
`auth` middleware is forward auth: it calls `GET /api/v1/auth/me` on users with
only the `Authorization` header and injects no identity headers.

| Router | Rule | Forward auth | Backend |
|--------|------|--------------|---------|
| `users-public` | health, login, Google sign-in, email-code verify and `users/register` paths | No | users |
| `users` | `/api/v1/(auth\|users\|roles\|modulos\|menus\|user-roles)` | Yes | users |
| `products` | `/api/v1/(products\|categories\|product-categories)` | Yes | products |
| `products-health` | `/api/v1/health/products` | No | products (`/health`) |
| `orders` | `/api/v1/orders` and below | Yes | orders |
| `orders-health` | `/api/v1/health/orders` | No | orders (`/actuator/health`) |
| `stock-ws` | `/ws/stock` | No (authenticated in-band, see 1.4.3) | products |
| `frontend` | every other path except `/api` and `/internal` | No | frontend |

No router matches `/internal/*`, so Traefik answers those requests with 404
(contracts 2).

#### 1.4.3 Stock websocket

The orders flow relies on `/ws/stock` only indirectly. The orders service never
opens a websocket; every order creation, edit, cancellation or deletion makes
orders call `PUT /internal/v1/stock/reservations/{orderId}` on products, and
products broadcasts `stock.updated` to the connected clients after its
transaction commits.

| Item | Detail |
|------|--------|
| Path | `/ws/stock`, router `stock-ws`; only the entrypoint headers middleware applies (no forward auth, rate limit or body limit) |
| Handshake | `Origin`, when present, must be in `WS_ALLOWED_ORIGINS` or the handshake is refused |
| Authentication | First frame `{"type":"auth","token":...}` within 5 seconds, validated by products through users `/api/v1/auth/me`; failure or silence closes with code 1008 |
| Events | `stock.updated` with product id, SKU, stock and timestamp, sent only to authenticated sockets |
| Implemented in | `product-service/app/api/ws.py` (`stock_socket`, `_authenticate`) |

### 1.5 Dependencies

What the orders service trusts from each dependency, how it validates the answer
and what happens when the dependency is down or answers something invalid. Every
outbound client has explicit timeouts (`order/src/main/java/ec/edu/espe/order/client/HttpClients.java`;
values in `orders.clients` of `application.yaml`).

| Dependency | Used for | What orders trusts | Validation of the answer | Unavailable or invalid |
|------------|----------|--------------------|--------------------------|------------------------|
| users `GET /api/v1/auth/me` (`UsersClient#fetchCurrentUser`), caller's bearer token forwarded | Identity of every request: user id, username, roles | The identity and roles in a 2xx answer | 401 means invalid credentials; a 2xx must carry `userId` and `username`; unknown JSON properties are ignored; missing roles become an empty set | The request is answered 401 for a 401 from users. Any other status, I/O error or timeout (connect 2 s, read 3 s) is answered 503. There is no fallback and no cache, so authentication never fails open |
| users `GET /internal/v1/users/{userId}` (`UsersDirectoryClient#find`), `X-Service-Token` | Confirm that the owner is an active `CLIENTE` before an order is created | `active` and `roles` of the 200 answer | 404 means the user is absent; a 200 must carry `userId`; unknown JSON properties are ignored | An absent, inactive or non-client user is refused with 403 and nothing is reserved. Any other status, I/O error or timeout is answered 503 |
| products `GET /internal/v1/products` (`ProductsClient#lookup`), `X-Service-Token` | SKU, name, unit price and active flag of each requested product | Those four fields | Every item must carry product id, SKU, name and a unit price with at most two decimals; ids that are absent or inactive are refused with 422 before anything is stored | A non-2xx status, I/O error, timeout (connect 2 s, read 5 s) or an invalid item is answered 503 and no order is stored |
| products `PUT /internal/v1/stock/reservations/{orderId}` (`ProductsClient#reserve`, `#release`), `X-Service-Token` | Reserve, resize or release the stock held by an order | The outcome: 2xx applied, 409 insufficient stock, 422 unavailable product | The calls are idempotent on the order id; 409 and 422 carry the offending product ids | Any other status, I/O error or timeout is answered 503 and the reservation may or may not have been applied, so orders releases it (creation, `releaseQuietly`) or restores the previous quantities (edits, cancel, delete, `restoreQuietly`) |
| `order_db` (MySQL) as `order_app`; Flyway as `order_migrator` at start-up | Orders, items, reference tables, status history | Its own foreign keys, triggers and CHECK constraints | Rule violations (SQLSTATE 45000, foreign key, CHECK) are translated to 409 or 422 with a generic message by `DatabaseRules#translate`; the stock reservation is compensated | An outage is answered with a generic 500. Hibernate runs with `ddl-auto: validate`, so the service refuses to start when the schema drifts from the mapping |
| API gateway (Traefik) | Edge authentication, rate limit, body limit, headers | Nothing: no identity header is read | The service validates the bearer token itself | If users is down, forward auth cannot succeed and the request does not reach orders |

### 1.6 Data flows

| ID | From | To | Protocol and credential | Boundary crossed |
|----|------|----|-------------------------|------------------|
| F-1 | Browser or script | Gateway `:8088` | HTTP, bearer JWT in `Authorization` (none on public routes) | TB-1 |
| F-2 | Browser | Gateway `/ws/stock` | Websocket upgrade over HTTP, `Origin` header, token in the first frame | TB-1 |
| F-3 | Gateway | users `/api/v1/auth/me` | HTTP forward auth, `Authorization` header only | TB-2 |
| F-4 | Gateway | users, products, orders, frontend | HTTP, the original request including `Authorization` | TB-2 |
| F-5 | Gateway | products `/ws/stock` | Proxied websocket | TB-2 |
| F-6 | orders | users `/api/v1/auth/me` | HTTP, the caller's bearer token forwarded | TB-3 |
| F-7 | orders | users `/internal/v1/users/{userId}` | HTTP, `X-Service-Token` (`USERS_SERVICE_TOKEN`) | TB-3 |
| F-8 | orders | products `/internal/v1/products` and `/internal/v1/stock/reservations/{orderId}` | HTTP, `X-Service-Token` (`PRODUCTS_SERVICE_TOKEN`) | TB-3 |
| F-9 | products | users `/api/v1/auth/me` | HTTP, the caller's bearer token forwarded (REST and websocket authentication) | TB-3 |
| F-10 | products | Connected websocket clients | `stock.updated` frames on the F-2 and F-5 connection, after the stock transaction commits | TB-2, TB-1 |
| F-11 | orders | `order_db` | MySQL over TCP as `order_app` (DML and `EXECUTE`); Flyway uses `order_migrator` | TB-4 |
| F-12 | users | `users_db` | PostgreSQL over TCP, account `users_app` | TB-4 |
| F-13 | products | `product_db` | PostgreSQL over TCP, account `product_app` | TB-4 |

### 1.7 Trust boundaries

The components fall into four zones: Z1 the host and internet (untrusted
clients), Z2 the edge (gateway), Z3 the services on the compose network and
Z4 the databases. A trust boundary (TB) is a crossing between zones, or between
two services: each service is its own trust domain even though they share Z3.

| Boundary | Crossing | Authentication at the crossing | What the receiver must not assume |
|----------|----------|--------------------------------|-----------------------------------|
| TB-1 Client to gateway (Z1 to Z2) | Browser or script to `:8088` | Bearer JWT checked by gateway forward auth; the websocket authenticates in-band | That the client is who it says, that its `Origin` is trusted, or that a body is small and well formed |
| TB-2 Gateway to services (Z2 to Z3) | Traefik to users, products, orders | Each service resolves the caller again through `/api/v1/auth/me` | That the gateway already authenticated the request: services are also reachable from other containers |
| TB-3 Service to service (inside Z3) | orders to users and products, products to users | `X-Service-Token` on `/internal/v1/*`; bearer passthrough on `/api/v1/auth/me` | That a peer answer is well formed (see 1.5), or that a caller on the network is another service |
| TB-4 Service to database (Z3 to Z4) | Each service to its own database | Per-service database account; orders also separates `order_migrator` (DDL) from `order_app` (DML) | That the runtime account may change the schema, triggers or foreign keys |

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
each layer enforces the rule on its own (defense in depth). `Location` points
to the row of the same threat in section 3.1, which names the file and symbol
of each control and the test that proves it.

| ID | STRIDE | Threat | Abuse scenario | CWE | Control | Layer | Implemented by | Verified by | Risk | Location |
|----|--------|--------|----------------|-----|---------|-------|----------------|-------------|------|----------|
| T-01 | S | Anonymous use of the orders API | The orders service accepts every request without a token today, so anyone who reaches the gateway can create or list orders. | CWE-306: Missing Authentication for Critical Functionality | The gateway runs forward auth against `/api/v1/auth/me` on protected API routes. The orders service resolves the caller again through `/api/v1/auth/me` and fails closed: 401 when users rejects the token, 503 when users is unreachable (contracts 1). | Gateway, Backend | `feat(gateway): authenticate api requests at the edge with forward auth`<br>`feat(orders): authenticate requests through the users service` | Gateway test against stub backends: request without token gets 401 and never reaches the backend. Orders integration test with a stubbed users service: no token 401, users down 503. | High (L3 x I3) | [3.1](#31-control-locations-and-evidence) |
| T-02 | S | Forged calls to internal endpoints | From any container on the compose network, or through a gateway rule widened later, an attacker calls `PUT /internal/v1/stock/reservations/{orderId}` to drain or release stock, or enumerates accounts through `/internal/v1/users/{userId}`. | CWE-288: Authentication Bypass Using an Alternate Path or Channel | The gateway never routes `/internal/v1/*`. Each callee requires `X-Service-Token`, compares it in constant time, and returns 401 with a generic body when it is missing or wrong, or when no token is configured (contracts 2). | Gateway, Backend | `feat(gateway): keep internal service paths unexposed`<br>`feat(products): authenticate internal calls with a service token`<br>`feat(users): add service-authenticated user lookup` | Gateway test: `/internal/v1/...` through the gateway never reaches a backend. pytest and users e2e: missing, wrong and unconfigured token all return 401. | High (L2 x I3) | [3.1](#31-control-locations-and-evidence) |
| T-03 | S | Order placed in another user's name | A `CLIENTE` sends `"userId": "<victim uuid>"` in `POST /api/v1/orders`, which `CreateOrderRequest` accepts today, so the order is attributed to the victim. | CWE-639: Authorization Bypass Through User-Controlled Key | `userId` is removed from request bodies; the owner is the `userId` returned by `/auth/me`. Unknown JSON properties are rejected with 400 (contracts 6). The `BEFORE UPDATE ON orders` trigger also rejects any change of `orders.user_id`, so the owner cannot be reassigned after creation. | Backend, Database | `feat(orders): take the order owner from the authenticated user` | Orders integration test: a body with `userId` gets 400; a created order is owned by the authenticated user. Direct SQL against the MySQL test container: changing `user_id` of an existing order fails. | High (L3 x I3) | [3.1](#31-control-locations-and-evidence) |
| T-04 | S | Hijacked or anonymous stock websocket | A malicious page opened by a logged-in user connects to `/ws/stock` with the victim's browser (cross-site websocket hijacking), or an anonymous script subscribes to the live stock feed. | CWE-1385: Missing Origin Validation in WebSockets | The handshake is refused when `Origin` is present and not in `WS_ALLOWED_ORIGINS`. The client must send `{"type":"auth"}` with its token within 5 seconds; it is validated through `/auth/me`, otherwise the socket closes with 1008. Tokens never travel in the URL. The gateway routes only `/ws/stock` (contracts 5). | Gateway, Backend | `feat(products): add authenticated stock websocket`<br>`feat(gateway): route stock websocket to products` | pytest websocket tests: foreign `Origin` refused; no auth message, late auth or bad token closed with 1008; valid token gets `auth.ok`. Gateway test: upgrade on `/ws/stock` reaches products. | Medium (L3 x I1) | [3.1](#31-control-locations-and-evidence) |
| T-05 | T | Client-chosen prices, SKU and names | A `CLIENTE` posts `"unitPrice": "0.01"` for an expensive product, which `CreateOrderItemRequest` accepts today, and the order total follows. | CWE-472: External Control of Assumed-Immutable Web Parameter | Items accept only `productId` and `quantity`. SKU, name and unit price come from `GET /internal/v1/products`; totals are computed by the server. | Backend | `feat(orders): price items from the product service`<br>`feat(products): add internal product lookup for order pricing` | Orders integration test with stubbed products: a body with `unitPrice` gets 400 and the stored price equals the catalog price. pytest for the lookup (unknown ids absent, soft-deleted reported inactive). | High (L3 x I3) | [3.1](#31-control-locations-and-evidence) |
| T-06 | T | Order references a user or product that does not exist or was withdrawn | A `CLIENTE` orders a random UUID or a soft-deleted product, or an order is stored for an owner that was deleted, leaving `order_db` rows that point to nothing. | CWE-348: Use of Less Trusted Source | API: the owner comes from `/auth/me` and products from the internal lookup; products absent from the lookup or reported `active: false` are rejected before anything is stored. Only then `sp_register_user_ref` and `sp_register_product_ref` upsert `ref_users` and `ref_products`. Database: foreign keys `orders.user_id` to `ref_users` and `order_items.product_id` to `ref_products`; `BEFORE INSERT ON orders` requires an active client and `BEFORE INSERT/UPDATE ON order_items` an active product, otherwise `SIGNAL SQLSTATE '45000'` (contracts 7). | Backend, Database | `feat(orders): register references before persisting an order`<br>`feat(products): add internal product lookup for order pricing`<br>`feat(orders): add user and product reference tables with foreign keys`<br>`feat(orders): register references through stored procedures`<br>`feat(orders): reject orders for inactive or non-client users in the database`<br>`feat(orders): reject order items for inactive products in the database` | API: orders integration test, an unknown or inactive product is rejected and nothing is persisted. Database: direct SQL against the MySQL test container, bypassing the API: insert with an unregistered id fails on the foreign key; insert for an inactive user or product fails with SQLSTATE 45000. | High (L3 x I3) | [3.1](#31-control-locations-and-evidence) |
| T-07 | T | Order workflow bypass | A `CLIENTE` edits or deletes an order after it was `CONFIRMED`, or an `OPERADOR` moves a `CANCELLED` order back to `CONFIRMED` after its stock was released. | CWE-841: Improper Enforcement of Behavioral Workflow | Server-side state machine: `PENDING` to `CONFIRMED` or `CANCELLED`, `CONFIRMED` to `COMPLETED` or `CANCELLED`; any other transition gets 409. Replace, item edits and soft delete are accepted only while the order is `PENDING` (contracts 6). | Backend | `feat(orders): let operators move orders through valid status transitions`<br>`feat(orders): edit pending order items and resync stock`<br>`feat(orders): soft delete pending orders and release stock` | Orders integration test: parameterized matrix over every (from, to) pair; edit and delete on a non-`PENDING` order are rejected. | High (L3 x I3) | [3.1](#31-control-locations-and-evidence) |
| T-08 | T | Overselling through concurrent orders | Two clients order the last unit at the same time; a read-then-write stock check lets both pass and stock goes negative. | CWE-367: Time-of-check Time-of-use (TOCTOU) Race Condition | Every delta of a reservation is applied in one database transaction with a conditional update (`stock = stock - :delta WHERE stock >= :delta`); either every delta applies or none (409 `INSUFFICIENT_STOCK`). `CHECK (stock >= 0)` on `products` is the last line. The orders service reserves before persisting the order (contracts 4.2, 7). | Backend, Database | `feat(products): reserve stock for an order in a single transaction`<br>`feat(orders): reserve stock on creation and compensate on failure` | pytest with a Postgres container: concurrent reservations for the last unit, exactly one succeeds. Direct SQL: an update that would make stock negative is rejected by the CHECK. | High (L2 x I3) | [3.1](#31-control-locations-and-evidence) |
| T-09 | T | Edited order not reflected in product stock | A `CLIENTE` raises a quantity from 1 to 50 or adds items to a `PENDING` order; the order now holds units that were never decremented in `product_db`, or removed units never return. | CWE-1284: Improper Validation of Specified Quantity in Input | Every edit (replace, add, change quantity, remove item) sends the full desired item set to `PUT /internal/v1/stock/reservations/{orderId}`. Products computes the per-product delta, checks it against real stock, applies all deltas or none (409), and broadcasts `stock.updated` after commit. The order change is kept only when the reservation succeeds. | Backend | `feat(orders): edit pending order items and resync stock`<br>`feat(products): adjust and release stock reservations`<br>`feat(products): broadcast stock changes after reservations` | Orders integration test with stubbed products: the reservation body after each edit matches the new item set. pytest: increase, decrease and idempotent repeat. e2e acceptance scenario: a websocket client sees stock drop after creation and again after a quantity increase. | High (L3 x I3) | [3.1](#31-control-locations-and-evidence) |
| T-10 | T | Clickjacking and content sniffing | A third-party site frames the SecureShop UI served through the gateway and tricks a logged-in `OPERADOR` into clicking a status change; responses without `nosniff` can be interpreted as active content. | CWE-1021: Improper Restriction of Rendered UI Layers or Frames | A Traefik headers middleware on every router sets security headers, such as framing denial (`X-Frame-Options: DENY` or CSP `frame-ancestors 'none'`), `X-Content-Type-Options: nosniff` and a restrictive `Referrer-Policy`. | Gateway | `feat(gateway): add security headers to every response` | Gateway test: every route (API, UI, health) returns the headers. | Medium (L2 x I2) | [3.1](#31-control-locations-and-evidence) |
| T-11 | R | Disputed order status change | An `OPERADOR` confirms or cancels an order and later denies it, or someone with database access changes `orders.status` and no trace remains. | CWE-778: Insufficient Logging | `orders.updated_by` holds the acting user. An `AFTER UPDATE ON orders` trigger writes `order_status_history(order_id, from_status, to_status, changed_by, changed_at)` whenever the status changes, including writes that bypass the API (contracts 7). | Database | `feat(orders): log status changes with a database trigger`<br>`feat(orders): let operators move orders through valid status transitions` | Direct SQL against the MySQL test container: a status update inserts exactly one history row. Orders integration test: `PATCH /status` records the operator in `changed_by`. | Medium (L2 x I2) | [3.1](#31-control-locations-and-evidence) |
| T-12 | R | Unattributable stock changes | Stock for a product drops by 30 and nobody can tell which order took it or whether a release was applied twice. | CWE-778: Insufficient Logging | Every applied delta writes `stock_movements(product_id, order_id, delta, stock_after, created_at)` in the same transaction as the stock change (contracts 7). | Backend, Database | `feat(products): record stock movements for audit` | pytest with a Postgres container: one movement row per applied delta; none on 409, 422 or an idempotent repeat. | Medium (L2 x I2) | [3.1](#31-control-locations-and-evidence) |
| T-13 | I | Reading other clients' orders | A `CLIENTE` iterates `GET /api/v1/orders/{id}` or calls `GET /api/v1/orders`, which returns every order today, and sees other clients' purchases and totals. | CWE-639: Authorization Bypass Through User-Controlled Key | For `CLIENTE`, listings are filtered by owner and `GET /{id}` returns 404 when the caller is not the owner, so the response does not reveal that the order exists. `OPERADOR` and `ADMIN` read all orders (contracts 6). | Backend | `feat(orders): scope order reads to the owner for clients` | Orders integration test: client B gets 404 on client A's order and only its own orders in the listing. | High (L3 x I2) | [3.1](#31-control-locations-and-evidence) |
| T-14 | I | Internal details in error responses | A malformed request or a database failure returns a stack trace, SQL text or class names that help an attacker map the schema. | CWE-209: Generation of Error Message Containing Sensitive Information | A catch-all handler returns `{status, error, message, path, timestamp}` with a generic message for every unexpected exception; details are logged on the server only (contracts 6). | Backend | `fix(orders): return generic messages for unexpected errors` | Orders integration test that forces an unexpected exception: the 500 body has the generic message and no exception class, SQL or stack trace. | Medium (L3 x I1) | [3.1](#31-control-locations-and-evidence) |
| T-15 | D | Request flooding and oversized payloads | A script sends thousands of requests per second, multi-megabyte JSON bodies, or `?size=100000` on order listings, exhausting threads, memory and database connections. | CWE-770: Allocation of Resources Without Limits or Throttling | Gateway rate limit on API routes and a request body size cap; the orders service caps page size at 50 (contracts 6). | Gateway, Backend | `feat(gateway): rate limit api routes`<br>`feat(gateway): cap request body size`<br>`fix(orders): cap page size on order listings` | Gateway test: a burst above the limit gets 429 and a body above the cap gets 413. Orders integration test: `size=1000` returns at most 50 items. | High (L3 x I2) | [3.1](#31-control-locations-and-evidence) |
| T-16 | D | Stock locked by dead orders | Orders that are cancelled, soft-deleted, or fail to persist after reserving keep their reservation, so units disappear from sale permanently; a `CLIENTE` can drain a product by creating and deleting pending orders in a loop. | CWE-772: Missing Release of Resource after Effective Lifetime | `CANCELLED` and soft delete send an empty reservation, which releases everything the order holds. When persisting a new order fails after the reservation, the orders service compensates by releasing it. Releases are always accepted, even for inactive products (contracts 4.2, 6). | Backend | `feat(orders): release stock when an order is cancelled`<br>`feat(orders): soft delete pending orders and release stock`<br>`feat(orders): reserve stock on creation and compensate on failure`<br>`feat(products): adjust and release stock reservations` | Orders integration test: an empty reservation is sent on cancel, on soft delete and after a forced persistence failure. pytest: releasing an inactive product is accepted. e2e acceptance scenario: stock returns to its previous value after a cancel. | High (L3 x I3) | [3.1](#31-control-locations-and-evidence) |
| T-17 | E | Wrong role performs an order action | `ADMIN` or `OPERADOR` creates an order, which the brief forbids, or a `CLIENTE` sets its own order to `COMPLETED`; the orders API checks no role today. | CWE-862: Missing Authorization | Role matrix from contracts 6: only `CLIENTE` creates and edits (own, `PENDING`); only `OPERADOR` changes status; others get 403. The `BEFORE INSERT ON orders` trigger rejects an owner that is not an active client, even if the API check is bypassed. | Backend, Database | `feat(orders): allow only clients to create orders`<br>`feat(orders): let operators move orders through valid status transitions`<br>`feat(orders): reject orders for inactive or non-client users in the database` | Orders integration test over the full role by endpoint matrix. Direct SQL against the MySQL test container: insert of an order for a `ref_users` row with `is_client = false` fails with SQLSTATE 45000. | High (L3 x I3) | [3.1](#31-control-locations-and-evidence) |
| T-18 | E | One person both creates and approves an order | The seed account `cvega` holds `CLIENTE` and `OPERADOR`, so the same person creates an order and confirms it. A former `CLIENTE` later switched to `OPERADOR` confirms orders they placed before the change. | CWE-266: Incorrect Privilege Assignment | Seed accounts get one of the two roles each. The users API rejects granting `CLIENTE` to an `OPERADOR` and the reverse. A trigger on `user_roles` raises `check_violation` for any write path. The orders service rejects a status change when the operator owns the order, which covers role changes over time that exclusivity alone does not. `order_db` enforces the same rule for any write path: the `BEFORE UPDATE ON orders` trigger raises `SQLSTATE '45000'` when the status changes and `updated_by` is missing or equals the order owner. | Backend, Database | `fix(users): split client and operator roles across seed accounts`<br>`feat(users): reject granting client and operator roles to the same user`<br>`feat(users): enforce client and operator exclusivity with a database trigger`<br>`feat(orders): block operators from changing their own orders`<br>`feat(db): reject status changes made by the order owner in order_db` | Users unit and Postgres e2e tests: the second role is rejected by the API; a direct SQL insert into `user_roles` fails with `check_violation`; the seed has no dual-role account. Orders integration test: a status change by an operator on its own order is rejected. Direct SQL against the MySQL test container: a status change with `updated_by` equal to the owner or `NULL` fails and leaves the status unchanged; a change by another user succeeds and is audited. | High (L2 x I3) | [3.1](#31-control-locations-and-evidence) |
| T-19 | E | OPERADOR acts outside order collection | An `OPERADOR` lists users with their personal data, reads roles and menus in the users service, or edits catalog prices in products, although the brief limits it to changing order status. | CWE-863: Incorrect Authorization | Users: `OPERADOR` keeps only the authentication endpoints. Products: catalog writes require `ADMIN`. | Backend | `fix(users): limit operator to authentication endpoints`<br>`fix(products): restrict catalog writes to admin` | Users e2e: an operator token gets 403 on users, roles, user-roles, modules and menus endpoints. pytest: an operator gets 403 on product and category writes. | High (L2 x I3) | [3.1](#31-control-locations-and-evidence) |
| T-20 | E | Debug tooling in the orders build | `spring-boot-h2console` and the H2 driver are packaged in the image's jar; the console is off by default, but one property (`SPRING_H2_CONSOLE_ENABLED=true`) or a `spring-boot:run` session with `spring-boot-devtools`, which turns it on by default, exposes a web console that accepts arbitrary JDBC URLs, a known path to code execution. | CWE-489: Active Debug Code | The H2 console and devtools are removed from the runtime dependencies, so no property can switch the console on. | Backend | `build(orders): remove h2 console and devtools from runtime` | Orders build check: the packaged jar contains neither artifact. Orders integration test: `/h2-console` is not served even with the property set. | Medium (L1 x I3) | [3.1](#31-control-locations-and-evidence) |
| T-21 | E | Runtime database account can rewrite the schema | The orders service runs `ddl-auto: update` with an account that holds every privilege on `order_db`; a SQL injection or a compromised orders container can drop the foreign keys and triggers of T-06, T-11 and T-17 and silently disable the database-layer controls. | CWE-250: Execution with Unnecessary Privileges | Flyway owns the schema (tables, foreign keys, procedures, triggers) and Hibernate runs with `ddl-auto: validate`, so the application no longer changes the schema and refuses to start on drift. Migrations run with a separate DDL account (`order_migrator`), and the runtime account (`order_app`) holds only DML and `EXECUTE`. | Database | `build(orders): manage schema with flyway and validate on startup`<br>`build(db): separate migration and runtime accounts for order_db` | Orders integration test: startup fails against a drifted schema. Direct SQL as the runtime account: `DROP TRIGGER`, `ALTER TABLE`, `DROP PROCEDURE` and `DROP FOREIGN KEY` are denied (`scripts/verify-order-db-privileges.sh`, run in CI). | Medium (L1 x I3) | [3.1](#31-control-locations-and-evidence) |

### 3.1 Control locations and evidence

Full paths are relative to the repository root. Symbols (class, method, trigger,
middleware, migration) are given instead of line numbers because lines drift.
Paths that start with `src/` or `test/` belong to `ms-users-nestjs/`; paths that
start with `app/` or `tests/` belong to `product-service/`; bare `V<n>__*.sql`
names are in `order/src/main/resources/db/migration/`; a bare `routes.yml` is
`api-gateway/routes.yml`. Orders test classes live under
`order/src/test/java/ec/edu/espe/order/` (in subpackages `api`, `db`, `security`, `service`,
`exception`, `client`);
e2e steps are in `e2e/acceptance.test.mjs`; Postman requests are in
`docs/postman/secure-shop.postman_collection.json` (folder / request). Text
marked "Gap" or "Inaccuracy" records a place where the evidence or the
description in section 3 does not match the code.

| ID | Control location | Evidence |
|----|------------------|----------|
| T-01 | `api-gateway/routes.yml` middleware `auth` (forwardAuth to `/api/v1/auth/me`), attached to routers `users`, `products`, `orders`<br>`order/src/main/java/ec/edu/espe/order/security/UsersServiceAuthenticationFilter.java` class `UsersServiceAuthenticationFilter`, `UsersClient`; `SecurityConfig.securityFilterChain` (`anyRequest().authenticated()`)<br>`ms-users-nestjs/src/auth/auth.controller.ts` method `me`; `ms-users-nestjs/src/app.module.ts` `APP_GUARD` `JwtAuthGuard` | Gateway: `api-gateway/test/cases/auth.sh` (`... without token -> 401`, `... with bad token -> 401`). Orders: `AuthenticationSecurityTests` (`requestWithoutAuthorizationHeaderIsRejectedWith401Json`, `usersAnswering401YieldsA401Json`, `unreachableUsersYieldsA503Json`). e2e step 1. Postman `05 Abuse cases / Orders without a token (T-01)`. |
| T-02 | `api-gateway/routes.yml`: no router matches `/internal/*`; router `frontend` rule excludes `PathRegexp(^/internal(/|$))`<br>`ms-users-nestjs/src/auth/guards/service-token/service-token.guard.ts` guard `ServiceTokenGuard` on `src/users/internal-users.controller.ts` `InternalUsersController` (`timingSafeEqual`)<br>`product-service/app/security/service_token.py` `require_service_token` (`hmac.compare_digest`) mounted by `app/api/internal/router.py` `internal_router` | Gateway: `api-gateway/test/cases/internal.sh` (`... is not exposed`, 404). Users: `service-token.guard.spec.ts` (`uses the same generic message for every failure`), `test/internal-users.e2e-spec.ts` (`returns 401 when the service token is missing`, `... is wrong`), `test/internal-users-unconfigured.e2e-spec.ts` (`rejects every request with 401, whatever token is sent`). Products: `tests/test_service_token.py` (`test_missing_header_is_rejected`, `test_wrong_token_is_rejected_with_the_same_generic_body`, `test_unconfigured_token_rejects_every_request`, `test_internal_router_is_prefixed_and_guarded`). e2e step 1. Postman `05 Abuse cases / Internal API through the gateway (T-02)`. |
| T-03 | `order/src/main/java/ec/edu/espe/order/dto/CreateOrderRequest.java` (no `userId` property)<br>`order/src/main/resources/application.yaml` `spring.jackson.deserialization.fail-on-unknown-properties: true`<br>`order/src/main/java/ec/edu/espe/order/service/impl/OrderServiceImpl.java` method `create` (owner is the `ownerId` argument taken from the authenticated principal)<br>`order/src/main/resources/db/migration/V8__order_status_transitions.sql` trigger `trg_orders_bu_validate` (rejects `NEW.user_id <> OLD.user_id`) | `OrderRequestBindingTests` (`theOwnerComesFromThePrincipal`, `anOwnerSentByTheClientIsRejectedWith400`). Database: `OrderStatusTransitionTests.ownerCannotChangeEvenWhenTheTransitionIsValid` (owner immutability). e2e step 7. Postman `05 Abuse cases / Owner in the body is rejected (T-03)`. |
| T-04 | `product-service/app/api/ws.py` functions `stock_socket` (Origin check) and `_authenticate` (first-message auth, 1008 on failure)<br>`product-service/app/core/config.py` `Settings.WS_ALLOWED_ORIGINS` / `ws_allowed_origins`, `WS_AUTH_TIMEOUT_SECONDS`; `compose.yaml` service `products` env `WS_ALLOWED_ORIGINS`<br>`api-gateway/routes.yml` router `stock-ws` (`Path(/ws/stock)` only) | Products: `tests/test_stock_websocket.py` (`test_unlisted_origin_is_refused_before_any_message`, `test_invalid_token_closes_with_1008`, `test_silence_closes_with_1008_after_the_timeout`, `test_token_in_the_url_does_not_authenticate`, `test_valid_token_is_acknowledged`). Gateway: `api-gateway/test/cases/websocket.sh` (`/ws/stock -> products without a token`, `/ws/other still falls to the frontend`). e2e step 4. Note: the pytest suite has no separate "late auth" case; a late first message is covered by the silence timeout test. |
| T-05 | `order/src/main/java/ec/edu/espe/order/dto/CreateOrderItemRequest.java` (only `productId`, `quantity`)<br>`order/src/main/java/ec/edu/espe/order/service/impl/OrderServiceImpl.java` methods `priceableProducts`, `newItem`, `recalculate`; `order/src/main/java/ec/edu/espe/order/client/ProductsClient.java`<br>`product-service/app/api/internal/products.py` function `lookup_products`<br>`order/src/main/resources/db/migration/V6__amount_invariants.sql` constraints `chk_item_subtotal`, `chk_item_unit_price` | `OrderRequestBindingTests.clientSuppliedPricesSkusAndNamesAreRejectedWith400`; `OrderServiceImplCreateTests.buildsItemsFromTheProductServiceAndRecomputesTotals`; `AmountInvariantsTests.subtotalThatIsNotPriceTimesQuantityIsRejected`; products `tests/test_internal_product_lookup.py` (`test_unknown_ids_are_absent`, `test_soft_deleted_product_is_reported_inactive`). e2e steps 5 and 6. Postman `05 Abuse cases / Price in the body is rejected (T-05)`. |
| T-06 | API: `order/src/main/java/ec/edu/espe/order/service/impl/OrderServiceImpl.java` methods `requireActiveClient`, `priceableProducts`, `create`; `order/src/main/java/ec/edu/espe/order/repository/ReferenceRegistry.java` (`CALL sp_register_user_ref`, `CALL sp_register_product_ref`)<br>`order/src/main/resources/db/migration/V2__reference_tables.sql` foreign keys `fk_orders_user`, `fk_items_product`; `V3__reference_procedures.sql` procedures `sp_register_user_ref`, `sp_register_product_ref`<br>`V4__order_user_triggers.sql` trigger `trg_orders_bi_validate_user`; `V5__order_item_product_triggers.sql` triggers `trg_order_items_bi_validate_product`, `trg_order_items_bu_validate_product` | API: `OrderCreationIntegrationTests` (`aUserUnknownToTheUsersServiceIsRejectedBeforeAnyReservation`, `aUserThatTheUsersServiceReportsInactiveIsRejectedBeforeAnyReservation`), `OrderServiceImplCreateTests` (`anUnknownProductIsRejectedAsUnavailableWithoutSaving`, `anInactiveProductIsRejectedAsUnavailableWithoutSaving`). Database: `ReferenceTablesTests` (`orderForUnknownUserIsRejectedByForeignKey`, `itemForUnknownProductIsRejectedByForeignKey`), `OrderUserTriggersTests` (`orderForInactiveUserIsRejected`), `OrderItemProductTriggersTests` (`itemForInactiveProductIsRejectedOnInsert`), `ReferenceProceduresTests`. Postman `05 Abuse cases / Unknown product (T-06)`; e2e step 7. |
| T-07 | `order/src/main/java/ec/edu/espe/order/service/impl/OrderServiceImpl.java` constant `TRANSITIONS`, methods `requireValidTransition`, `requirePending`, `requireEditableOrder`<br>`order/src/main/resources/db/migration/V8__order_status_transitions.sql` trigger `trg_orders_bu_validate` (same transition table, enforced for writes that bypass the API) | Database: `OrderStatusTransitionTests` (`allowedTransitionsAreAccepted`, `forbiddenTransitionsAreRejected`; parameterized over the transition pairs). API: `OrderEditIntegrationTests.everyEditOnAConfirmedOrderIs409WithoutRemoteCalls`, `OrderDeleteIntegrationTests.onlyPendingOrdersCanBeDeleted`, `OrderCancellationIntegrationTests.anInvalidTransitionNeverTouchesTheReservation`. e2e step 9. Postman `06 Operator flow / CLIENTE cannot edit a confirmed order (T-07)`, `Invalid transition back to PENDING (T-07)`. Note: the full (from, to) matrix is tested at the database layer, not through the HTTP API. |
| T-08 | `product-service/app/services/stock.py` function `set_reservation` (row locks with `with_for_update`, conditional `update(Product).where(Product.stock >= delta)`, one transaction)<br>`product-service/app/models/product.py` constraint `chk_product_stock`<br>`order/src/main/java/ec/edu/espe/order/service/impl/OrderServiceImpl.java` method `reserveStock` (reserve before persisting) | `product-service/tests/test_stock_reservation_create.py` (`test_two_reservations_race_for_the_last_unit_and_exactly_one_wins`, `test_insufficient_stock_leaves_every_product_untouched`, `test_database_rejects_negative_stock`); `tests/test_stock_reservation_adjust.py` (`test_concurrent_identical_requests_for_a_new_order_apply_the_delta_once`); `OrderServiceImplReservationTests.reservesExactlyTheRequestedQuantitiesBeforePersistingUnderTheSameOrderId`. Postman `05 Abuse cases / Quantity above stock (T-08)`; e2e step 7. |
| T-09 | `order/src/main/java/ec/edu/espe/order/service/impl/OrderServiceImpl.java` methods `edit`, `applyEdit`, `replace`, `addItem`, `changeItemQuantity`, `removeItem` (full desired set to `productsClient.reserve`, previous quantities restored on failure via `restoreQuietly`)<br>`product-service/app/api/internal/stock.py` function `put_reservation`; `app/services/stock.py` `set_reservation`; `app/services/stock_events.py` `stock_events.broadcast` (called after commit) | `OrderEditIntegrationTests` (`increasingAQuantitySendsTheFullDesiredQuantitiesAndRecomputesTotals`, `removingAnItemShrinksTheReservationAndTheTotal`, `aDatabaseRejectionAfterTheReservationRestoresThePreviousQuantities`); products `tests/test_stock_reservation_adjust.py` (`test_increase_takes_only_the_difference`, `test_decrease_returns_the_difference`, `test_repeating_the_same_body_is_a_no_op`), `tests/test_stock_events.py` (`test_events_are_published_after_the_transaction_commits`). e2e step 6. Postman `04 Client orders / Change item quantity to 3`, `Stock decreased by 3 in total (T-09)`. |
| T-10 | `api-gateway/routes.yml` middleware `security-headers` (`contentTypeNosniff`, `frameDeny`, `referrerPolicy: no-referrer`), attached to the `web` entrypoint in `api-gateway/traefik.yml` (`entryPoints.web.http.middlewares`), and middleware `api-csp` (`frame-ancestors 'none'`) on every `/api` router | Gateway: `api-gateway/test/cases/headers.sh` (`check_common` for `/api`, public, 401, `/ping`, frontend and `/ws/stock`; `/api route has a restrictive CSP`). Inaccuracy in the control text: the headers middleware is an entrypoint middleware, not a per-router one, and the file itself notes that the 404 Traefik answers when no router matches (for example `/internal`) is not wrapped and is not tested. |
| T-11 | `order/src/main/resources/db/migration/V7__order_status_history.sql` table `order_status_history`, column `orders.updated_by`, trigger `trg_orders_au_log_status`<br>`order/src/main/java/ec/edu/espe/order/service/impl/OrderServiceImpl.java` method `writeStatus` (sets `updatedBy` to the caller) | `OrderStatusHistoryTests` (`statusChangeWritesExactlyOneHistoryRow`, `updateThatDoesNotChangeTheStatusWritesNoHistory`, `everyStatusChangeIsLoggedInOrder`); `OrderStatusIntegrationTests.anOperatorConfirmsAPendingOrderAndTheDatabaseRecordsTheActor`; `OrderServiceImplStatusTests.recordsTheOperatorAsTheActorOfTheChange`. |
| T-12 | `product-service/app/services/stock.py` function `set_reservation` (`insert(StockMovement)` in the same transaction as the stock update)<br>`product-service/app/models/stock_movement.py` class `StockMovement` (`chk_stock_movement_delta`, `chk_stock_movement_stock_after`) | `product-service/tests/test_stock_movements.py` (`test_reserving_records_a_negative_movement`, `test_releasing_records_a_positive_movement`, `test_rejected_requests_record_nothing`, `test_no_op_requests_record_nothing`, `test_a_rolled_back_adjustment_keeps_the_previous_movements`). |
| T-13 | `order/src/main/java/ec/edu/espe/order/service/impl/OrderServiceImpl.java` methods `findAll` (owner filter via `canSeeEveryOrder`) and `findById` (404 for a non-owner)<br>`order/src/main/java/ec/edu/espe/order/security/SecurityConfig.java` `securityFilterChain` (GET allowed for `CLIENTE`, `OPERADOR`, `ADMIN`) | `OrderReadIntegrationTests` (`aClientListsOnlyTheirOwnOrdersAndNeverTheDeletedOnes`, `aClientGets404ForSomeoneElsesOrder`, `anOperatorAndAnAdminCanReadAnyOrder`). Postman `04 Client orders / Another CLIENTE cannot read this order (T-13)`. |
| T-14 | `order/src/main/java/ec/edu/espe/order/exception/ApiExceptionHandler.java` handlers `unexpected` (`Exception`), `database` (`DataAccessException`, `TransactionException`), `constraintViolation`; `order/src/main/java/ec/edu/espe/order/exception/DatabaseRules.java` method `translate` | `GenericErrorMessagesTests` (`anUnexpectedExceptionIsAGeneric500`, `aDatabaseOutageIsAGeneric500`, `anUnmappedIntegrityViolationIsAGeneric409`); `OrderCreationErrorMappingTests.unexpectedFailuresAreMappedToAGeneric500`; `OrderSortIntegrationTests.sortingByAnUnknownPropertyIsA400WithoutDetails`. Scope: only the orders service has this handler; the users and products services were not part of this control. |
| T-15 | `api-gateway/routes.yml` middlewares `rate-limit` (per source IP, 50 req/s, burst 100) and `body-limit` (`maxRequestBodyBytes: 1048576`) on every `/api` router<br>`order/src/main/resources/application.yaml` `spring.data.web.pageable.max-page-size: 50`<br>`ms-users-nestjs/src/auth/auth.controller.ts` method `login` (`@Throttle` 5 per 60 s, the control cited in section 5 for CWE-307) | Gateway: `api-gateway/test/cases/ratelimit.sh` (`burst of 40 requests ... rejected with 429`, run against a copy of `routes.yml` with a lowered limit), `api-gateway/test/cases/bodysize.sh` (`2 MiB body to /api/v1/orders -> 413`, `exactly 1 MiB body passes`). Orders: `OrderPaginationIntegrationTests.aHugePageSizeIsCappedAtFifty`. Postman `05 Abuse cases / Body above 1 MiB (T-15)` and `08 Brute force / Sixth failed login is throttled (CWE-307)`. Note: the rate limit is tested only against the lowered copy of the configuration, not against the shipped 50 req/s value. |
| T-16 | `order/src/main/java/ec/edu/espe/order/service/impl/OrderServiceImpl.java` methods `cancel` and `softDelete` (`productsClient.release`), `create` (`releaseQuietly` on persistence failure), `restoreQuietly`<br>`product-service/app/services/stock.py` function `set_reservation` (an empty reservation releases; releases are accepted for inactive products) | `OrderCancellationIntegrationTests.cancellingAPendingOrderReleasesItsReservationAndRecordsTheStatus`; `OrderDeleteIntegrationTests.deletingAPendingOrderReleasesItsStockAndHidesItFromReads`; `OrderServiceImplReservationTests` (`aFailingSaveReleasesTheReservationAndReportsAGeneric500`, `aCommitFailureIsCompensatedToo`); products `tests/test_stock_reservation_adjust.py` (`test_release_is_accepted_for_an_inactive_product`, `test_empty_list_releases_everything_and_removes_the_rows`). e2e step 10. Postman `06 Operator flow / Stock restored (T-16)`, `07 Soft delete / Stock restored after delete`. |
| T-17 | `order/src/main/java/ec/edu/espe/order/security/SecurityConfig.java` method `securityFilterChain` (role matrix by method and path)<br>`order/src/main/resources/db/migration/V4__order_user_triggers.sql` trigger `trg_orders_bi_validate_user`<br>`order/src/main/java/ec/edu/espe/order/service/impl/OrderServiceImpl.java` method `requireActiveClient` | API: `OrderCreationAuthorizationTests` (`adminGets403Json`, `operadorGets403Json`), `OrderStatusIntegrationTests.clientsAndAdminsCannotChangeTheStatus`, `OrderEditIntegrationTests.operatorsAndAdminsCannotEditItems`, `OrderDeleteIntegrationTests.operatorsAndAdminsCannotDelete`. Database: `OrderUserTriggersTests.orderForNonClientUserIsRejected`. e2e step 8. Postman `05 Abuse cases / ADMIN cannot create orders (T-17)`, `CLIENTE cannot change order status (T-17)`, `ADMIN cannot change order status (T-17)`. Note: there is no single test that walks the whole role by endpoint matrix; coverage is spread over the classes above. |
| T-18 | Seed: `ms-users-nestjs/src/database/seed-data.ts` (`cvega` CLIENTE only, `amendoza` OPERADOR only)<br>API: `ms-users-nestjs/src/user-roles/role-exclusivity.ts` (`violatesRoleExclusivity`, `isRoleExclusivityViolation`) used by `src/user-roles/user-roles.service.ts`<br>Database: `ms-users-nestjs/src/database/migrations/1765411200000-user-roles-exclusivity-trigger.ts` trigger `trg_user_roles_client_operator_exclusive` on `user_roles`<br>Orders: `order/src/main/java/ec/edu/espe/order/service/impl/OrderServiceImpl.java` method `requireStatusChangeAllowed` (rejects an operator who owns the order)<br>Orders database: `order/src/main/resources/db/migration/V9__reject_owner_status_changes.sql` trigger `trg_orders_bu_validate` (rejects a status change when `NEW.updated_by` is `NULL` or equals `OLD.user_id`) | Users: `src/database/seed-data.spec.ts` (`never gives a seed user both CLIENTE and OPERADOR`, `keeps cvega as client only and amendoza as operator only`), `test/user-roles-exclusivity.e2e-spec.ts` (`rejects granting OPERADOR to a client with 409`, `rejects granting CLIENTE to an operator with 409`), `test/user-roles-trigger.e2e-spec.ts` (`rejects a raw INSERT that gives OPERADOR to a client`, `serializes concurrent inserts so only one of CLIENTE and OPERADOR wins`). Orders: `OrderStatusIntegrationTests.anOperatorCannotChangeTheStatusOfAnOrderTheyOwn` (API); database: `OrderStatusTransitionTests` (`ownerCannotChangeTheStatusOfTheirOwnOrder`, `statusChangeWithoutAnActorIsRejected`, `statusChangeByAnotherUserIsAcceptedAndAudited`). e2e step 3. Postman `02 Users and roles (ADMIN) / Assign OPERADOR to the same user is rejected (T-18)`. |
| T-19 | Users: `ms-users-nestjs/src/auth/guards/roles/roles.guard.ts` guard `RolesGuard` registered as `APP_GUARD` in `src/app.module.ts`, with `@Roles('ADMIN')` (or `'ADMIN', 'CLIENTE'`) on every handler of `users`, `roles`, `user-roles`, `modulos` and `menus` controllers; `OPERADOR` appears in none<br>Products: `product-service/app/security/roles.py` constants `PRODUCT_WRITE_ROLES`, `CATEGORY_WRITE_ROLES`, `PRODUCT_CATEGORY_WRITE_ROLES`, `ADMIN_ONLY` (all `ROLE_ADMIN`), enforced by `require_roles` in `app/security/dependencies.py` | Users: `test/operator-access.e2e-spec.ts` (`every route of the service is classified`, `forbids an operator on %s %s` for every users, roles, user-roles, modulos and menus route). Products: `tests/test_catalog_write_roles.py` (`test_operator_cannot_create_a_product`, `test_operator_cannot_update_a_product`, `test_operator_cannot_create_a_category`, `test_operator_cannot_manage_product_categories`). e2e step 8. Postman `05 Abuse cases / OPERADOR cannot list users (T-19)`. |
| T-20 | `order/pom.xml`: no `spring-boot-h2console`, H2 driver or `spring-boot-devtools` dependency; Maven Enforcer rule `ban-development-tooling` (`bannedDependencies`, bound to `validate`) fails the build if `com.h2database:h2`, `spring-boot-devtools` or `spring-boot-h2console` enters the dependency tree in any scope, so none can reach the repackaged jar | `order/src/test/java/ec/edu/espe/order/api/RuntimeSurfaceIntegrationTests.java` (`developmentToolingIsNotOnTheClasspath` for `org.h2.Driver`, the H2 console auto-configuration and devtools classes; `theH2ConsoleIsNotServed`). The artifact itself is guarded by the Enforcer rule, which runs in the `orders:test` Nx target (`./mvnw verify` includes `validate`). |
| T-21 | `order/src/main/resources/application.yaml` `spring.jpa.hibernate.ddl-auto: validate`; Flyway migrations `order/src/main/resources/db/migration/V1__baseline.sql` to `V9__reject_owner_status_changes.sql`<br>`order/docker/initdb/01-create-accounts.sh` accounts `order_migrator` (all privileges) and `order_app` (`SELECT, INSERT, UPDATE, DELETE, EXECUTE`)<br>`compose.yaml` service `orders` env `SPRING_DATASOURCE_USERNAME: order_app`, `SPRING_FLYWAY_USER: order_migrator` | Privileges: `scripts/verify-order-db-privileges.sh` (`DROP TRIGGER`, `ALTER TABLE`, `DROP PROCEDURE`, `DROP FOREIGN KEY` denied for `order_app`; triggers and foreign keys still fire), run by the `compose` job in `.github/workflows/ci.yml`. Schema: `SchemaMigrationTests` (`hibernateOnlyValidatesTheSchema`, `flywayAppliesTheBaselineMigration`). Startup on drift: `SchemaDriftStartupTests.theApplicationRefusesToStartWhenTheSchemaDriftsFromTheMapping` (migrates a private MySQL container, drops `orders.observations`, and asserts the application context fails with Hibernate's `SchemaManagementException`). |

Gaps found while mapping (none of the 21 controls is missing from the code):

- T-07: the (from, to) matrix is a database test, not an HTTP test.
- T-10: the headers apply per entrypoint, and responses Traefik answers with 404
  because no router matches are not covered.
- T-15: the shipped rate limit value is not exercised by a test, only a lowered copy.
- T-14: the generic error handler exists only in the orders service.

## 4. Coverage of the mandatory cases

| Case from the brief | Threats | Defense in depth |
|---------------------|---------|------------------|
| One user holding `CLIENTE` and `OPERADOR` approves its own order | T-18 | Users API + `users_db` trigger + orders own-order check + `order_db` trigger |
| User and products of an order must exist, checked by API and database | T-06, T-17 | `/auth/me` and product lookup + reference tables filled by stored procedures, foreign keys and triggers in `order_db` |
| Every product in an edited order is decremented in the real product database | T-09, T-08, T-16 | Products reservation API + `CHECK (stock >= 0)` + `stock_movements` |
| `OPERADOR` only changes order status and does nothing in users | T-19, T-17, T-18 | Users and products role checks + orders role matrix |
| `CLIENTE` creates orders from catalog products; `ADMIN` cannot create orders | T-17, T-05, T-06 | Orders role matrix + catalog pricing + `BEFORE INSERT ON orders` trigger |
| Websocket shows that orders decrement stock | T-09, T-04 | Post-commit `stock.updated` events on an authenticated, origin-checked socket |

STRIDE totals: S 4, T 6, R 2, I 2, D 2, E 5 (21 threats).

## 5. Accepted or deferred risks

| ID | Risk | CWE | Decision and reason |
|----|------|-----|---------------------|
| A-01 | Every seed account shares one password hard-coded in `ms-users-nestjs/src/database/seed-data.ts`. | CWE-259: Use of Hard-coded Password | Accepted for local evaluation only. The seed exists so graders can log in with known accounts; a real deployment must not run it. |
| A-02 | `.env.example` is used directly by the one-command start-up (`docker compose --env-file .env.example up`), so its values for `JWT_SECRET`, the service tokens and the database passwords are working demo secrets committed to the repository, not placeholders. `DEMO_ACCESS_CODE` is a reusable code for seed accounts; it is commented out in `.env.example` and only active if enabled. | CWE-798: Use of Hard-coded Credentials | Accepted for local evaluation only; README.md labels them demo-only, says not to reuse them, and tells readers to copy the file to `.env` and change every secret for any other use. CWE-798 is ALLOWED-WITH-REVIEW; reviewed: the set mixes a signing key, service tokens and passwords, so the parent fits it better than CWE-259 or CWE-321 alone. |
| A-03 | No TLS: the gateway entrypoint is plain HTTP on `127.0.0.1:8088`, and service-to-service and database traffic is cleartext on the compose network. | CWE-319: Cleartext Transmission of Sensitive Information | Accepted. The published port is bound to loopback and every hop stays on one host. Any deployment beyond the local machine needs TLS termination at Traefik first. |
| A-04 | Stock hoarding: a `CLIENTE` can keep units reserved in `PENDING` orders indefinitely; reservations do not expire. A per-client cap on pending orders now exists (`orders.limits.max-pending-per-client: 5` in `order/src/main/resources/application.yaml`, checked in `OrderServiceImpl` method `requirePendingCapacity`, tested by `PendingOrderLimitIntegrationTests`), so only the expiry part of this risk remains. | CWE-770: Allocation of Resources Without Limits or Throttling | Deferred. The gateway rate limit (T-15) only slows it down. A reservation expiry job or a per-client limit would close it. |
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
