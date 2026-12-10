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
values in `orders.clients` of `application.yaml`) and forwards the correlation id
of the current request (`RequestIdInterceptor`, see T-22). The timeouts are
exercised by T-24.

| Dependency | Used for | What orders trusts | Validation of the answer | Unavailable or invalid |
|------------|----------|--------------------|--------------------------|------------------------|
| users `GET /api/v1/auth/me` (`UsersClient#fetchCurrentUser`), caller's bearer token forwarded | Identity of every request: user id, username, roles | The identity and roles in a 2xx answer | 401 means invalid credentials; a 2xx must carry `userId` and `username`; unknown JSON properties are ignored; missing roles become an empty set | The request is answered 401 for a 401 from users. Any other status, I/O error or timeout (connect 2 s, read 3 s) is answered 503. There is no fallback and no cache, so authentication never fails open |
| users `GET /internal/v1/users/{userId}` (`UsersDirectoryClient#find`), `X-Service-Token` | Confirm that the owner is an active `CLIENTE` before an order is created | `active` and `roles` of the 200 answer | 404 means the user is absent; a 200 must carry a `userId` equal to the id that was asked for, and an answer for a different user is an invalid answer (`UsersDirectoryClient#find`); unknown JSON properties are ignored | An absent, inactive or non-client user is refused with 403 and nothing is reserved. Any other status, I/O error, timeout or invalid answer is answered 503 and nothing is written. Tests: `UsersDirectoryClientTests#anAnswerForADifferentUserIsAnInvalidUpstreamAnswer`, `OrderCreationIntegrationTests#aUsersAnswerForADifferentUserIs503AndWritesNothing` |
| products `GET /internal/v1/products` (`ProductsClient#lookup`), `X-Service-Token` | SKU, name, unit price and active flag of each requested product | Those four fields | Every item must carry product id, SKU, name and a unit price that is not negative and has at most two decimals; an item for a product that was not requested, or a product repeated in the answer, is invalid (`ProductsClient#lookup`); ids that are absent or inactive are refused with 422 before anything is stored | A non-2xx status, I/O error, timeout (connect 2 s, read 5 s) or an invalid item is answered 503 and no order is stored. Tests: `ProductsClientTests#anAnswerWithAProductThatWasNotRequestedIsRejected`, `#anAnswerThatRepeatsAProductIsRejected`, `#negativePricesAreRejectedAsAnInvalidAnswer` |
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
rating is the inherent risk before the control.

## 3. STRIDE analysis

### 3.1 Threats per STRIDE category

| STRIDE category | Threats | IDs |
|-----------------|---------|-----|
| Spoofing | 4 | T-01, T-02, T-03, T-04 |
| Tampering | 6 | T-05, T-06, T-07, T-08, T-09, T-10 |
| Repudiation | 3 | T-11, T-12, T-22 |
| Information disclosure | 3 | T-13, T-14, T-23 |
| Denial of service | 3 | T-15, T-16, T-24 |
| Elevation of privilege | 5 | T-17, T-18, T-19, T-20, T-21 |
| Total | 24 | |

### 3.2 How to read the matrix

Paths in the evidence column are relative to the repository root, with these
shortcuts. Java paths that start with `security/`, `service/`, `dto/`,
`exception/`, `client/`, `controller/`, `repository/`, `config/` or `logging/` belong to the orders
service under `order/src/main/java/ec/edu/espe/order/`. Bare `V<n>__*.sql` names
are in `order/src/main/resources/db/migration/`. Symbols (class, method,
trigger, middleware, migration) are given instead of line numbers because lines
drift.

Tests are written as `Class#method` for Java (orders test classes live under
`order/src/test/java/ec/edu/espe/order/`, in the subpackages `api`, `db`,
`security`, `service`, `exception` and `client`), as a file plus test name for
pytest (`product-service/tests/`) and Jest (`ms-users-nestjs/`), and as a file
plus check message for the gateway scripts (`api-gateway/test/cases/`). The e2e
steps are in `e2e/acceptance.test.mjs`; Postman requests are in
`docs/postman/secure-shop.postman_collection.json` (folder / request).

When a control serves several threats it appears in each row, and the row says
what the control does for that threat. Where a threat has controls in more than
one layer, each layer enforces the rule on its own (defense in depth).

### 3.3 Threat matrix

| ID | STRIDE category | Asset or operation | Scenario and impact | CWE and justification | Mitigation control | Implementation evidence | Test and expected result |
|----|-----------------|--------------------|---------------------|-----------------------|--------------------|-------------------------|--------------------------|
| T-01 | Spoofing | Orders API, every operation (orders service) | An anonymous caller, or any container on the compose network that can reach `orders:8080`, sends requests to `/api/v1/orders` without a token. A service that accepts them lets the caller create orders and list every order, and nothing downstream can tell who did what. | CWE-306: Missing Authentication for Critical Functionality. Creating and reading orders is a critical function; with no authentication step in front of it, an unidentified caller is treated as a legitimate one. | The gateway runs forward auth against `/api/v1/auth/me` on the `orders` router. The orders service authenticates again by forwarding the bearer token to the same endpoint and fails closed: 401 when users rejects the token or no bearer is sent, 503 when users is unreachable (contracts 1). The second layer exists because the service is reachable on the network without the gateway. | `api-gateway/routes.yml`: middleware `auth` on router `orders`<br>`security/UsersServiceAuthenticationFilter.java`: `UsersServiceAuthenticationFilter#doFilterInternal`<br>`security/UsersClient.java`: `UsersClient#fetchCurrentUser`<br>`security/SecurityConfig.java`: `securityFilterChain` (`anyRequest().authenticated()`)<br>`ms-users-nestjs/src/auth/auth.controller.ts`: `me` | `api-gateway/test/cases/auth.sh`, check `$path without token -> 401` for `/api/v1/orders`: 401 and the backend is not reached<br>`AuthenticationSecurityTests#requestWithoutAuthorizationHeaderIsRejectedWith401Json`: 401 with a JSON body<br>`AuthenticationSecurityTests#usersAnswering401YieldsA401Json`: 401<br>`AuthenticationSecurityTests#unreachableUsersYieldsA503Json`: 503<br>e2e step 1; Postman `05 Abuse cases / Orders without a token (T-01)` |
| T-02 | Spoofing | Internal endpoints of users and products (`/internal/v1/*`), called by orders | From any container on the compose network, or through a gateway rule widened by mistake, an attacker calls `PUT /internal/v1/stock/reservations/{orderId}` to drain or release stock, or `GET /internal/v1/users/{userId}` to enumerate accounts and roles. Endpoints that trust the network accept any caller: stock is corrupted and account data is disclosed. | CWE-288: Authentication Bypass Using an Alternate Path or Channel. The internal API is meant for orders only, but the network path used by other containers is an alternate channel that skips user authentication; without a credential on that channel, reaching it is enough. | The gateway never routes `/internal/v1/*`. Each callee requires `X-Service-Token`, compares it in constant time and returns 401 with a generic body when the token is missing or wrong, or when no token is configured (contracts 2). | `api-gateway/routes.yml`: no router matches `/internal/*`; router `frontend` rule excludes `^/internal(/\|$)`<br>`ms-users-nestjs/src/auth/guards/service-token/service-token.guard.ts`: `ServiceTokenGuard` (`timingSafeEqual`) on `ms-users-nestjs/src/users/internal-users.controller.ts`: `InternalUsersController`<br>`product-service/app/security/service_token.py`: `require_service_token` (`hmac.compare_digest`), mounted by `product-service/app/api/internal/router.py`: `internal_router` | `api-gateway/test/cases/internal.sh`, checks `$path is not exposed` (including `/internal/v1/users/x`) and `PUT /internal/v1/stock/reservations/x is not exposed`: 404, nothing reaches a backend<br>`ms-users-nestjs/test/internal-users.e2e-spec.ts`: `returns 401 when the service token is missing`, `returns 401 when the service token is wrong`<br>`ms-users-nestjs/test/internal-users-unconfigured.e2e-spec.ts`: `rejects every request with 401, whatever token is sent`<br>`product-service/tests/test_service_token.py`: `test_missing_header_is_rejected`, `test_wrong_token_is_rejected_with_the_same_generic_body`, `test_unconfigured_token_rejects_every_request` (all 401)<br>e2e step 1; Postman `05 Abuse cases / Internal API through the gateway (T-02)` |
| T-03 | Spoofing | Order creation and owner attribution (`POST /api/v1/orders`, `orders.user_id`) | A `CLIENTE` sends a victim's UUID as the owner in the create body. A service that binds the owner from the body attributes the order to the victim: it shows in the victim's list, counts against the victim's limits and can be approved against the victim. | CWE-639: Authorization Bypass Through User-Controlled Key. The owner id is a key the client controls, and the service uses it to decide whose order this is without checking it against the authenticated caller. | `userId` is not part of any request body; the owner is the `userId` returned by `/auth/me`. Unknown JSON properties are rejected with 400 (contracts 6). The `BEFORE UPDATE ON orders` trigger also rejects any change of `orders.user_id`, so the owner cannot be reassigned after creation. | `dto/CreateOrderRequest.java` (no `userId` property)<br>`order/src/main/resources/application.yaml`: `spring.jackson.deserialization.fail-on-unknown-properties: true`<br>`service/impl/OrderServiceImpl.java`: `create` (owner is the `ownerId` argument taken from the principal)<br>`V8__order_status_transitions.sql`: trigger `trg_orders_bu_validate` (rejects `NEW.user_id <> OLD.user_id`) | `OrderRequestBindingTests#anOwnerSentByTheClientIsRejectedWith400`: 400 and `create` is never invoked<br>`OrderRequestBindingTests#theOwnerComesFromThePrincipal`: 201 and `create` receives the caller's id<br>`OrderUserTriggersTests#changingTheOwnerOfAnOrderIsRejected`: direct SQL fails with SQLSTATE 45000 and `user_id` is unchanged<br>e2e step 7; Postman `05 Abuse cases / Owner in the body is rejected (T-03)` |
| T-04 | Spoofing | Stock websocket `/ws/stock` (products service), the channel that shows the effect of orders on stock | A page on another origin opens the socket from a victim's browser (cross-site websocket hijacking), or an anonymous script subscribes. Without origin and authentication checks on the handshake, any page and any client can read the live stock feed, which reveals order activity. | CWE-1385: Missing Origin Validation in WebSockets. Browsers do not apply the same-origin policy to websocket handshakes, so a server that never compares `Origin` to an allowlist accepts connections started by any page. | The handshake is refused when `Origin` is present and not in `WS_ALLOWED_ORIGINS`. The client must send `{"type":"auth"}` with its token within 5 seconds; products validates it through `/auth/me` and closes with 1008 otherwise. Tokens never travel in the URL. The gateway routes only `/ws/stock` (contracts 5). | `product-service/app/api/ws.py`: `stock_socket` (origin check), `_authenticate` (first-message auth)<br>`product-service/app/core/config.py`: `Settings.WS_ALLOWED_ORIGINS`, `WS_AUTH_TIMEOUT_SECONDS`<br>`compose.yaml`: service `products`, env `WS_ALLOWED_ORIGINS`<br>`api-gateway/routes.yml`: router `stock-ws` (`Path(/ws/stock)` only) | `product-service/tests/test_stock_websocket.py`: `test_unlisted_origin_is_refused_before_any_message` (handshake refused, users never called), `test_invalid_token_closes_with_1008`, `test_silence_closes_with_1008_after_the_timeout`, `test_token_in_the_url_does_not_authenticate` (closed with 1008), `test_valid_token_is_acknowledged` (`auth.ok`)<br>`api-gateway/test/cases/websocket.sh`, checks `/ws/stock -> products without a token` and `/ws/other still falls to the frontend`<br>e2e step 4 |
| T-05 | Tampering | Item prices, SKUs, names and order totals (`POST /api/v1/orders`, item edits) | A `CLIENTE` adds `"unitPrice": "0.01"` (or its own SKU and name) to an item of an expensive product. A service that binds those fields prices the order at the attacker's value, so the recorded total and the money owed are wrong. | CWE-472: External Control of Assumed-Immutable Web Parameter. The unit price is data the application assumes the client cannot change, yet it is accepted in the request; trusting it lets the client set the price. | Items accept only `productId` and `quantity`. SKU, name and unit price come from `GET /internal/v1/products` and totals are computed by the server. In `order_db`, CHECK constraints require subtotal = unit price x quantity and a non-negative price. | `dto/CreateOrderItemRequest.java` (only `productId`, `quantity`)<br>`service/impl/OrderServiceImpl.java`: `priceableProducts`, `newItem`, `recalculate`<br>`client/ProductsClient.java`: `ProductsClient#lookup`<br>`product-service/app/api/internal/products.py`: `lookup_products`<br>`V6__amount_invariants.sql`: constraints `chk_item_subtotal`, `chk_item_unit_price` | `OrderRequestBindingTests#clientSuppliedPricesSkusAndNamesAreRejectedWith400`: 400 and `create` is never invoked<br>`OrderServiceImplCreateTests#buildsItemsFromTheProductServiceAndRecomputesTotals`: stored prices and total equal the catalog values<br>`AmountInvariantsTests#subtotalThatIsNotPriceTimesQuantityIsRejected`: direct SQL fails the CHECK<br>`product-service/tests/test_internal_product_lookup.py`: `test_unknown_ids_are_absent`, `test_soft_deleted_product_is_reported_inactive`<br>e2e steps 5 and 6; Postman `05 Abuse cases / Price in the body is rejected (T-05)` |
| T-06 | Tampering | References to users and products in `order_db` (`orders.user_id`, `order_items.product_id`, `ref_users`, `ref_products`) | A `CLIENTE` orders a random UUID or a soft-deleted product, or an order is stored for an owner that was deleted or is not a client. Without existence checks, `order_db` holds orders that point to entities that never existed or were withdrawn, so they cannot be fulfilled and their totals refer to phantom products. | CWE-348: Use of Less Trusted Source. The service would act on a claim about a user or product that comes from the request or from its own earlier data, instead of from the owning service, which is the authoritative source. | API: the owner comes from `/auth/me` and is confirmed as an active client through the users internal lookup; products absent from the products lookup or reported `active: false` are rejected before anything is stored. Only then do `sp_register_user_ref` and `sp_register_product_ref` upsert `ref_users` and `ref_products`. Database: foreign keys `orders.user_id` to `ref_users` and `order_items.product_id` to `ref_products`; `BEFORE INSERT ON orders` requires an active client and `BEFORE INSERT` and `BEFORE UPDATE ON order_items` an active product, otherwise `SIGNAL SQLSTATE '45000'` (contracts 7). | `service/impl/OrderServiceImpl.java`: `requireActiveClient`, `priceableProducts`, `create`<br>`repository/ReferenceRegistry.java`: `CALL sp_register_user_ref`, `CALL sp_register_product_ref`<br>`V2__reference_tables.sql`: foreign keys `fk_orders_user`, `fk_items_product`<br>`V3__reference_procedures.sql`: procedures `sp_register_user_ref`, `sp_register_product_ref`<br>`V4__order_user_triggers.sql`: trigger `trg_orders_bi_validate_user`<br>`V5__order_item_product_triggers.sql`: triggers `trg_order_items_bi_validate_product`, `trg_order_items_bu_validate_product` | API: `OrderCreationIntegrationTests#aUserUnknownToTheUsersServiceIsRejectedBeforeAnyReservation`: 403, no reservation and no order row<br>`OrderCreationIntegrationTests#aUserThatTheUsersServiceReportsInactiveIsRejectedBeforeAnyReservation`: 403, nothing written<br>`OrderServiceImplCreateTests#anUnknownProductIsRejectedAsUnavailableWithoutSaving` and `#anInactiveProductIsRejectedAsUnavailableWithoutSaving`: `ProductUnavailableException`, nothing saved<br>Database, bypassing the API: `ReferenceTablesTests#orderForUnknownUserIsRejectedByForeignKey` and `#itemForUnknownProductIsRejectedByForeignKey` (foreign key error 1452), `OrderUserTriggersTests#orderForInactiveUserIsRejected`, `OrderItemProductTriggersTests#itemForInactiveProductIsRejectedOnInsert` (SQLSTATE 45000, no row)<br>`ReferenceProceduresTests`; e2e step 7; Postman `05 Abuse cases / Unknown product (T-06)` |
| T-07 | Tampering | Order status and order edits (`PATCH /api/v1/orders/{id}/status`, `PUT`, item and delete endpoints) | A `CLIENTE` edits or deletes an order after it was `CONFIRMED`, or an `OPERADOR` moves a `CANCELLED` order back to `CONFIRMED` after its stock was released. Without a state machine the order contradicts the stock reservation: goods are committed with no reserved stock, or a closed order is reopened. | CWE-841: Improper Enforcement of Behavioral Workflow. The order lifecycle is a sequence of allowed steps, and a service that accepts any step at any time lets a caller skip or reverse them. | Server-side state machine: `PENDING` to `CONFIRMED` or `CANCELLED`, `CONFIRMED` to `COMPLETED` or `CANCELLED`; any other transition gets 409. Replace, item edits and soft delete are accepted only while the order is `PENDING` (contracts 6). The same transition table is enforced by the `BEFORE UPDATE ON orders` trigger for writes that bypass the API. | `service/impl/OrderServiceImpl.java`: constant `TRANSITIONS`, `requireValidTransition`, `requirePending`, `requireEditableOrder`<br>`V8__order_status_transitions.sql`: trigger `trg_orders_bu_validate` | API: `OrderStatusIntegrationTests#anInvalidTransitionIs409AndChangesNothing` (parameterized over 10 invalid from and to pairs): 409, status and history unchanged<br>`OrderEditIntegrationTests#everyEditOnAConfirmedOrderIs409WithoutRemoteCalls`: 409, no reservation call, items unchanged<br>`OrderDeleteIntegrationTests#onlyPendingOrdersCanBeDeleted`: 409, order not deleted<br>`OrderCancellationIntegrationTests#anInvalidTransitionNeverTouchesTheReservation`: 409, no reservation call<br>Database: `OrderStatusTransitionTests#allowedTransitionsAreAccepted` (4 pairs accepted), `OrderStatusTransitionTests#forbiddenTransitionsAreRejected` (8 pairs fail with SQLSTATE 45000, status unchanged)<br>e2e step 9; Postman `06 Operator flow (OPERADOR) / CLIENTE cannot edit a confirmed order (T-07)`, `Invalid transition back to PENDING (T-07)` |
| T-08 | Tampering | Product stock (`products.stock` in `product_db`, written by `PUT /internal/v1/stock/reservations/{orderId}`) | Two clients order the last unit at the same time. A read-then-write stock check lets both pass and stock goes negative, so one order is accepted for goods that do not exist. | CWE-367: Time-of-check Time-of-use (TOCTOU) Race Condition. The stock is checked in one step and decremented in another; between them a concurrent request changes the state the check relied on. | Every delta of a reservation is applied in one database transaction with row locks and a conditional update (`stock >= delta`); either every delta applies or none (409 `INSUFFICIENT_STOCK`). `CHECK (stock >= 0)` on `products` is the last line. The orders service reserves before persisting the order (contracts 4.2, 7). | `product-service/app/services/stock.py`: `set_reservation` (`with_for_update`, conditional `update(Product)` filtered on `Product.stock >= delta`)<br>`product-service/app/models/product.py`: constraint `chk_product_stock`<br>`service/impl/OrderServiceImpl.java`: `reserveStock` (reserve before persisting) | `product-service/tests/test_stock_reservation_create.py`: `test_two_reservations_race_for_the_last_unit_and_exactly_one_wins` (statuses are 200 and 409, stock ends at 0), `test_insufficient_stock_leaves_every_product_untouched` (409, nothing applied), `test_database_rejects_negative_stock` (direct SQL fails)<br>`product-service/tests/test_stock_reservation_adjust.py`: `test_concurrent_identical_requests_for_a_new_order_apply_the_delta_once`<br>`OrderServiceImplReservationTests#reservesExactlyTheRequestedQuantitiesBeforePersistingUnderTheSameOrderId`<br>`OrderServiceImplReservationTests#insufficientStockStopsTheCreationWithoutSaving`: nothing saved<br>e2e step 7; Postman `05 Abuse cases / Quantity above stock (T-08)` |
| T-09 | Tampering | Stock reservation of an edited order (`PUT /internal/v1/stock/reservations/{orderId}`; replace, add, change and remove item) | A `CLIENTE` raises a quantity from 1 to 50 or adds items to a `PENDING` order. If the edit is saved without touching stock, the order holds units that were never decremented in `product_db`, or removed units never return. | CWE-1284: Improper Validation of Specified Quantity in Input. The edited quantity is input whose required property is that real stock covers it once the previous reservation is accounted for; accepting it without that check breaks the property. | Every edit sends the full desired item set to the reservation endpoint. Products computes the per-product delta, checks it against real stock, applies all deltas or none (409), and broadcasts `stock.updated` after commit. The order change is kept only when the reservation succeeds, and the previous quantities are restored when a later step fails. | `service/impl/OrderServiceImpl.java`: `edit`, `applyEdit`, `replace`, `addItem`, `changeItemQuantity`, `removeItem`, `restoreQuietly`<br>`product-service/app/api/internal/stock.py`: `put_reservation`<br>`product-service/app/services/stock.py`: `set_reservation`<br>`product-service/app/services/stock_events.py`: `stock_events.broadcast` (after commit) | `OrderEditIntegrationTests#increasingAQuantitySendsTheFullDesiredQuantitiesAndRecomputesTheTotals`: the reservation body holds the new quantities and the total follows<br>`OrderEditIntegrationTests#aQuantityBeyondTheStockIs409AndNothingChanges`: 409 `INSUFFICIENT_STOCK`, items and total unchanged<br>`OrderEditIntegrationTests#aDatabaseRejectionAfterTheReservationRestoresThePreviousQuantities`: 422 and the previous quantities are reserved again<br>`product-service/tests/test_stock_reservation_adjust.py`: `test_increase_takes_only_the_difference`, `test_decrease_returns_the_difference`, `test_repeating_the_same_body_is_a_no_op`<br>`product-service/tests/test_stock_events.py`: `test_events_are_published_after_the_transaction_commits`<br>e2e step 6; Postman `04 Client orders (CLIENTE) / Stock decreased by 3 in total (T-09)` |
| T-10 | Tampering | SecureShop UI and API responses served through the gateway (framing and content type) | A third-party site frames the UI and tricks a logged-in `OPERADOR` into clicking a status change; responses without `nosniff` can be interpreted as active content. The user's intent is altered without the server seeing a forged request. | CWE-1021: Improper Restriction of Rendered UI Layers or Frames. A response that can be rendered inside a frame of another origin lets that origin overlay or hide the controls the user clicks. | Traefik applies the `security-headers` middleware to every response (`frameDeny`, `contentTypeNosniff`, `referrerPolicy: no-referrer`) and the `api-csp` middleware (`frame-ancestors 'none'`) to every `/api` router. | `api-gateway/routes.yml`: middlewares `security-headers`, `api-csp`<br>`api-gateway/traefik.yml`: `entryPoints.web.http.middlewares` | `api-gateway/test/cases/headers.sh`, function `check_common` for `/api`, public, 401, `/ping`, frontend and `/ws/stock` responses, plus the check `/api route has a restrictive CSP`: every response carries the headers |
| T-11 | Repudiation | Order status changes (`orders.order_status`, `order_status_history`) | An `OPERADOR` confirms or cancels an order and later denies it, or someone with database access changes the status and no trace remains. Without a record, a dispute about who approved an order cannot be settled. | CWE-778: Insufficient Logging. Status changes are security-relevant events; when they are not recorded with the actor, nobody can be held to them. | `orders.updated_by` holds the acting user. An `AFTER UPDATE ON orders` trigger writes `order_status_history(order_id, from_status, to_status, changed_by, changed_at)` whenever the status changes, including writes that bypass the API (contracts 7). | `V7__order_status_history.sql`: table `order_status_history`, column `orders.updated_by`, trigger `trg_orders_au_log_status`<br>`service/impl/OrderServiceImpl.java`: `writeStatus` (sets `updatedBy` to the caller) | `OrderStatusHistoryTests#statusChangeWritesExactlyOneHistoryRow`: one row with from, to and `changed_by`<br>`OrderStatusHistoryTests#updateThatDoesNotChangeTheStatusWritesNoHistory`: no row<br>`OrderStatusIntegrationTests#anOperatorConfirmsAPendingOrderAndTheDatabaseRecordsTheActor`: 200, and `updated_by` and `changed_by` equal the operator<br>`OrderServiceImplStatusTests#recordsTheOperatorAsTheActorOfTheChange` |
| T-12 | Repudiation | Stock movements (`stock_movements` in `product_db`, products service) | Stock for a product drops by 30 and nobody can tell which order took it or whether a release was applied twice. Without a movement record, the stock history cannot be reconciled with orders. | CWE-778: Insufficient Logging. Every change of stock is a security-relevant event; without a per-change record there is nothing to audit. | Every applied delta writes `stock_movements(product_id, order_id, delta, stock_after, created_at)` in the same transaction as the stock change (contracts 7), so a rolled-back change leaves no movement. | `product-service/app/services/stock.py`: `set_reservation` (`insert(StockMovement)` in the same transaction)<br>`product-service/app/models/stock_movement.py`: `StockMovement` (`chk_stock_movement_delta`, `chk_stock_movement_stock_after`) | `product-service/tests/test_stock_movements.py`: `test_reserving_records_a_negative_movement`, `test_releasing_records_a_positive_movement` (one row per applied delta), `test_rejected_requests_record_nothing`, `test_no_op_requests_record_nothing` (no rows), `test_a_rolled_back_adjustment_keeps_the_previous_movements` |
| T-22 | Repudiation | Traceability of actions and denials on orders across gateway, orders, products and users (status changes, creations, stock movements; the correlation id and the audit log) | An `OPERADOR` disputes a status change, a `CLIENTE` denies having created an order, or a stock movement in products cannot be matched to the order request that caused it, because each service logs on its own and nothing ties the lines of one request together. A caller can also send an `X-Request-Id` containing CR or LF, or a value of any length, so that a service that copies it into its logs writes forged lines that look like events of another request or actor. The dispute cannot be settled and the log cannot be trusted as evidence. | CWE-223: Omission of Security-relevant Information. The logs omit the one piece of information that identifies the source of an action across services, the request it belongs to, and denials (401, 403, ownership) are not recorded at all. CWE-778 (T-11, T-12) was considered and not reused: it covers a security event that is not recorded or is recorded without details, while here each service does record its events and the missing element is the link between them. CWE-117 (Improper Output Neutralization for Logs) is the secondary weakness, for the forged lines; both are Base entries with usage ALLOWED. | Orders assigns a correlation id to every request before the security filter chain runs: it accepts the incoming `X-Request-Id` only when it matches `[A-Za-z0-9._-]{1,64}` (the same rule as the users service middleware), replaces anything else, including CR and LF, with a UUID, echoes it in the response header, and prints it on every log line through the MDC. Every outbound call to users and products carries it. A dedicated `audit` logger writes one line per relevant event (`event= outcome= actor= order=`) for creations, edits, status changes, deletions, ownership denials, role denials (403) and missing credentials (401); every value is sanitized to a short safe character set. In the database, `order_status_history` (T-11) remains the record that does not depend on logs. | `logging/RequestId.java`: `RequestId#resolve`<br>`logging/RequestIdFilter.java`: `RequestIdFilter#doFilterInternal` (`@Order(Ordered.HIGHEST_PRECEDENCE)`, MDC key `requestId`, response header)<br>`order/src/main/resources/application.yaml`: `logging.pattern.level`<br>`client/RequestIdInterceptor.java`, registered in `client/HttpClients.java`: `HttpClients#restClient`<br>`logging/AuditLog.java`: `AuditLog#write`, `AuditLog#value` (sanitizing)<br>`service/impl/OrderServiceImpl.java`: calls to `AuditLog` in `create`, `edit`, status change, `softDelete` and the ownership checks<br>`security/SecurityConfig.java`: `securityFilterChain` (401 entry point, 403 access denied handler)<br>`ms-users-nestjs/src/common/middleware/request-id/request-id.middleware.ts`: `RequestIdMiddleware` (same rule in users) | `RequestIdIntegrationTests#aValidIncomingRequestIdIsEchoedEvenOnAnUnauthorizedResponse`: 401 and the response header equals the incoming id<br>`RequestIdIntegrationTests#anInvalidRequestIdIsReplacedByAGeneratedOne` (8 values, among them CR and LF, a trailing newline and 65 characters): the response header is a generated UUID, different from the input, with a single value<br>`RequestIdIntegrationTests#aRequestIdOfExactlySixtyFourCharactersIsAccepted`: echoed unchanged<br>`RequestIdIntegrationTests#everyOutboundCallCarriesTheIncomingRequestId`: users authentication, users lookup, products lookup and reservation all receive `inbound-42`<br>`HttpClientsRequestIdTests#theRequestIdOfTheCurrentRequestIsSentOnTheWire`: 1 header on the wire; `#noHeaderIsSentWhenThereIsNoCurrentRequest`: none<br>`AuditLogIntegrationTests#aCreationIsAuditedWithRequestIdActorAndOrderId`, `#aStatusChangeIsAuditedWithTheTransition`, `#anOwnershipDenialOnAStatusChangeIsAudited`, `#aRoleDenialIsAuditedWithTheActor`, `#aMissingTokenIsAuditedAsAnAuthenticationFailure`: the log line carries `[request id]`, outcome, actor, order and, where it applies, the transition or reason<br>`AuditLogTests#aPathCarryingLineBreaksCannotForgeASecondAuditEvent`: a path with CR and LF and a fake `event=ORDER_DELETED` yields exactly one audit line, without the forged event<br>`AuditLogTests#separatorsInsideAValueAreNeutralized`, `#aValueIsCutAtTwoHundredCharacters`: spaces and `=` are replaced and values are capped at 200 characters |
| T-13 | Information disclosure | Orders of other clients (`GET /api/v1/orders`, `GET /api/v1/orders/{id}`) | A `CLIENTE` iterates ids on `GET /api/v1/orders/{id}` or calls `GET /api/v1/orders` on a service that returns every order, and sees other clients' purchases and totals. | CWE-639: Authorization Bypass Through User-Controlled Key. The order id in the path is a key the client controls; a service that returns whatever the key points to, without comparing the owner to the caller, discloses other users' records. | For `CLIENTE`, listings are filtered by owner and `GET /{id}` returns 404 when the caller is not the owner, so the response does not reveal that the order exists. `OPERADOR` and `ADMIN` read all orders (contracts 6). | `service/impl/OrderServiceImpl.java`: `findAll` (owner filter via `canSeeEveryOrder`), `findById` (404 for a non-owner)<br>`security/SecurityConfig.java`: `securityFilterChain` (GET allowed for `CLIENTE`, `OPERADOR`, `ADMIN`) | `OrderReadIntegrationTests#aClientListsOnlyTheirOwnOrdersAndNeverTheDeletedOnes`: 200 with only the caller's order<br>`OrderReadIntegrationTests#aClientGets404ForSomeoneElsesOrder`: 404<br>`OrderReadIntegrationTests#anOperatorAndAnAdminCanReadAnyOrder`: 200<br>Postman `04 Client orders (CLIENTE) / Another CLIENTE cannot read this order (T-13)` |
| T-14 | Information disclosure | Error responses of the orders API | A malformed request or a database failure returns a stack trace, SQL text or class names that help an attacker map the schema and plan injection. | CWE-209: Generation of Error Message Containing Sensitive Information. Default error handling copies internal exception text into the response, which is exactly the information an attacker needs. | A catch-all handler returns `{status, error, message, path, timestamp}` with a generic message for every unexpected exception; details are logged on the server only (contracts 6). Database rule violations are translated to fixed messages. | `exception/ApiExceptionHandler.java`: handlers `unexpected` (`Exception`), `database` (`DataAccessException`, `TransactionException`), `constraintViolation`<br>`exception/DatabaseRules.java`: `translate` | `GenericErrorMessagesTests#anUnexpectedExceptionIsAGeneric500`, `#aDatabaseOutageIsAGeneric500`, `#anUnmappedIntegrityViolationIsAGeneric409`: generic status and message, and the body contains none of the leaky fragments<br>`OrderCreationErrorMappingTests#unexpectedFailuresAreMappedToAGeneric500`<br>`OrderSortIntegrationTests#sortingByAnUnknownPropertyIsA400WithoutDetails` |
| T-23 | Information disclosure | Bearer tokens, service tokens and other secrets in the orders logs | The orders service handles the caller's bearer token and two service tokens. If it logged request headers, outbound calls or exception text that contain them, anyone with read access to the log stream (operators, log aggregation, a support export) could replay a bearer to act as that user or use a service token to call the internal endpoints of users and products. | CWE-532: Insertion of Sensitive Information into Log File. The weakness is exactly the act of writing credentials to a log file, where they outlive the request and reach a wider audience than the system that needs them. Base, usage ALLOWED. | Nothing in the service logs headers or bodies. Audit lines are built from identifiers, enum names, counts and fixed reasons only, and free text such as order observations is never written. There is no HTTP request logging and no `logging.level` override in the configuration, so framework debug output of requests is not enabled. Failures that are logged carry the status or the exception message of the dependency call, not the request that was sent. | `logging/AuditLog.java`: class contract and `AuditLog#value`<br>`order/src/main/resources/application.yaml`: `logging` holds only the pattern, no levels<br>`client/UsersDirectoryClient.java`, `client/ProductsClient.java`: failures logged as `log.warn` with the status code only | `LogSecretsIntegrationTests#aCreationAndAStatusChangeNeverLogTheBearerOrTheServiceTokens`: after a 201 and a 200 the captured output contains the audit events and none of the two bearer values, the two service tokens, `Bearer `, `authorization` or `x-service-token`<br>`LogSecretsIntegrationTests#rejectedAndFailedRequestsDoNotLogSecretsEither`: the same absence after a 403, a 401, a 503 from users and a 503 from products, with `ACCESS_DENIED` and `AUTHENTICATION_REQUIRED` present<br>`AuditLogIntegrationTests#anEditIsAuditedWithCountsAndNeverWithTheObservationsText`: the observations text does not appear in the output |
| T-15 | Denial of service | Availability of the orders API and its database connections (gateway entrypoint, `GET /api/v1/orders`) | A script sends thousands of requests per second, multi-megabyte JSON bodies, or `?size=100000` on order listings. Without limits it exhausts threads, memory and database connections and the order flow stops. | CWE-770: Allocation of Resources Without Limits or Throttling. Request rate, body size and page size each allocate server resources on demand; with no cap, one caller can claim them all. | Gateway rate limit per source IP and a 1 MiB body cap on every `/api` router, placed before forward auth so floods are rejected before any call to users. The orders service caps page size at 50 (contracts 6). | `api-gateway/routes.yml`: middlewares `rate-limit` (50 req/s, burst 100) and `body-limit` (`maxRequestBodyBytes: 1048576`)<br>`order/src/main/resources/application.yaml`: `spring.data.web.pageable.max-page-size: 50` | `api-gateway/test/cases/ratelimit.sh`, check `burst of 40 requests: ... rejected with 429` (run against a copy of `routes.yml` with a lowered limit)<br>`api-gateway/test/cases/bodysize.sh`, checks `2 MiB body to /api/v1/orders -> 413` and `exactly 1 MiB body passes`<br>`OrderPaginationIntegrationTests#aHugePageSizeIsCappedAtFifty`: 200 with 50 items<br>Postman `05 Abuse cases / Body above 1 MiB (T-15)` |
| T-16 | Denial of service | Stock availability (reservations held by orders, products service) | Orders that are cancelled, soft-deleted, or fail to persist after reserving keep their reservation, so units disappear from sale permanently. A `CLIENTE` can drain a product by creating and deleting pending orders in a loop. | CWE-772: Missing Release of Resource after Effective Lifetime. A reservation is a resource with a lifetime tied to its order; when the order ends without releasing it, the resource stays allocated. | `CANCELLED` and soft delete send an empty reservation, which releases everything the order holds. When persisting a new order fails after the reservation, orders compensates by releasing it. Releases are always accepted, even for inactive products (contracts 4.2, 6). | `service/impl/OrderServiceImpl.java`: `cancel`, `softDelete` (`productsClient.release`), `create` (`releaseQuietly` on a persistence failure), `restoreQuietly`<br>`product-service/app/services/stock.py`: `set_reservation` (an empty reservation releases; accepted for inactive products) | `OrderCancellationIntegrationTests#cancellingAPendingOrderReleasesItsReservationAndRecordsTheStatus`: 200 and an empty reservation is sent<br>`OrderDeleteIntegrationTests#deletingAPendingOrderReleasesItsStockAndHidesItFromReads`: 204 and an empty reservation is sent<br>`OrderServiceImplReservationTests#aFailingSaveReleasesTheReservationAndReportsAGeneric500`: the reservation is released, generic 500<br>`product-service/tests/test_stock_reservation_adjust.py`: `test_release_is_accepted_for_an_inactive_product`, `test_empty_list_releases_everything_and_removes_the_rows`<br>e2e step 10; Postman `06 Operator flow (OPERADOR) / Stock restored (T-16)`, `07 Soft delete (CLIENTE) / Stock restored after delete` |
| T-24 | Denial of service | Request threads and outbound connections of the orders service (calls to users and products during every request) | The users or the products service hangs instead of failing, for example under load or after a partial failure. Every orders request that needs it waits for an answer that does not come, holds its request thread and its connection, and a few such requests are enough to starve the service; when the hang occurs during a reservation, the order flow may also stop half-way and leave stock held or an order half written. | CWE-1088: Synchronous Access of Remote Resource without Timeout. The orders service calls both dependencies synchronously inside the request; the weakness is a synchronous call to a remote resource with no timeout or an infinite one. Base, usage ALLOWED, catalog status Incomplete. CWE-400 was not used: it is a Class with usage DISCOURAGED, and CWE-770 (T-15) concerns caps on what a caller can request, not the wait on a dependency. | Every outbound client is built with an explicit connect and read timeout (users: 2 s and 3 s; products: 2 s and 5 s, from `orders.clients.*`). A timeout is an invalid upstream answer: the request ends with 503 and no order, item, history or reference row is written, because persistence starts only after the lookups. When the reservation call times out the outcome is unknown, so the service sends a release for the order before answering 503. Authentication never fails open (1.5). | `client/HttpClients.java`: `HttpClients#restClient` (`HttpClient` connect timeout, request factory read timeout)<br>`config/ClientsConfig.java`: three clients built with `ClientsProperties.Upstream` timeouts<br>`order/src/main/resources/application.yaml`: `orders.clients.users` and `orders.clients.products` (`connect-timeout`, `read-timeout`)<br>`service/impl/OrderServiceImpl.java`: `reserveStock` (release on `UpstreamUnavailableException`), `releaseQuietly` | `DependencyTimeoutIntegrationTests#aStalledDependencyIs503WithinTheBoundAndLeavesNoRows` (4 cases: users authentication, users directory lookup, products catalog lookup, products reservation; each stalls for 4 s against a 300 ms read timeout): 503 in under 2.5 s and the five order tables are empty<br>`DependencyTimeoutIntegrationTests#aStalledReservationIsFollowedByAReleaseSoNoStockStaysHeld`: 503 and the products service receives two reservation calls, the reservation and the compensating release<br>`UsersClientTests#aSlowUsersServiceTimesOutAsUnavailable`: a users service that answers after 1.5 s makes a client with 300 ms timeouts throw `UpstreamUnavailableException` |
| T-17 | Elevation of privilege | Order operations by role (`POST /api/v1/orders`, `PATCH .../status`, edit and delete endpoints) | `ADMIN` or `OPERADOR` creates an order, which the brief forbids, or a `CLIENTE` sets its own order to `COMPLETED`. A service that checks no role lets any authenticated user perform any order action. | CWE-862: Missing Authorization. Authentication says who the caller is, not what the caller may do; without a role check on each operation, every authenticated user holds every privilege. | Role matrix from contracts 6: only `CLIENTE` creates and edits (own, `PENDING`); only `OPERADOR` changes status; others get 403. The `BEFORE INSERT ON orders` trigger rejects an owner that is not an active client, even if the API check is bypassed. | `security/SecurityConfig.java`: `securityFilterChain` (role matrix by method and path)<br>`service/impl/OrderServiceImpl.java`: `requireActiveClient`<br>`V4__order_user_triggers.sql`: trigger `trg_orders_bi_validate_user` | `OrderCreationAuthorizationTests#adminGets403Json`, `#operadorGets403Json`: 403 and `create` is never invoked<br>`OrderStatusIntegrationTests#clientsAndAdminsCannotChangeTheStatus`: 403, status stays `PENDING`<br>`OrderEditIntegrationTests#operatorsAndAdminsCannotEditItems`: 403<br>`OrderDeleteIntegrationTests#operatorsAndAdminsCannotDelete`: 403, order not deleted<br>`OrderUserTriggersTests#orderForNonClientUserIsRejected`: direct SQL fails with SQLSTATE 45000 and no order row is written<br>e2e step 8; Postman `05 Abuse cases / ADMIN cannot create orders (T-17)`, `CLIENTE cannot change order status (T-17)`, `ADMIN cannot change order status (T-17)` |
| T-18 | Elevation of privilege | Order approval (`PATCH /api/v1/orders/{id}/status`) and role assignment (`user_roles` in `users_db`) | One person both creates and approves an order: a seed account that holds `CLIENTE` and `OPERADOR`, or a former `CLIENTE` switched to `OPERADOR` who confirms orders placed before the change. The separation of duties between buyer and approver is lost. | CWE-266: Incorrect Privilege Assignment. The accumulated roles give one identity both sides of a control that is meant to be split between two. | Seed accounts get one of the two roles each. The users API rejects granting `CLIENTE` to an `OPERADOR` and the reverse, and a trigger on `user_roles` raises `check_violation` for any write path. The orders service rejects a status change when the operator owns the order, which covers role changes over time that exclusivity alone does not. `order_db` enforces the same rule for any write path: `trg_orders_bu_validate` raises SQLSTATE 45000 when the status changes and `updated_by` is missing or equals the order owner. | `ms-users-nestjs/src/database/seed-data.ts` (`cvega` `CLIENTE` only, `amendoza` `OPERADOR` only)<br>`ms-users-nestjs/src/user-roles/role-exclusivity.ts`: `violatesRoleExclusivity`, `isRoleExclusivityViolation`, used by `ms-users-nestjs/src/user-roles/user-roles.service.ts`<br>`ms-users-nestjs/src/database/migrations/1765411200000-user-roles-exclusivity-trigger.ts`: trigger `trg_user_roles_client_operator_exclusive`<br>`service/impl/OrderServiceImpl.java`: `requireStatusChangeAllowed`<br>`V9__reject_owner_status_changes.sql`: trigger `trg_orders_bu_validate` | `ms-users-nestjs/src/database/seed-data.spec.ts`: `never gives a seed user both CLIENTE and OPERADOR`<br>`ms-users-nestjs/test/user-roles-exclusivity.e2e-spec.ts`: `rejects granting OPERADOR to a client with 409`, `rejects granting CLIENTE to an operator with 409`<br>`ms-users-nestjs/test/user-roles-trigger.e2e-spec.ts`: `rejects a raw INSERT that gives OPERADOR to a client` (SQLSTATE 23514, `check_violation`)<br>`OrderStatusIntegrationTests#anOperatorCannotChangeTheStatusOfAnOrderTheyOwn`: 403, status stays `PENDING`, no history row<br>`OrderStatusTransitionTests#ownerCannotChangeTheStatusOfTheirOwnOrder`, `#statusChangeWithoutAnActorIsRejected`: SQLSTATE 45000, status unchanged, no history row<br>`OrderStatusTransitionTests#statusChangeByAnotherUserIsAcceptedAndAudited`: the change applies and one history row is written<br>e2e step 3; Postman `02 Users and roles (ADMIN) / Assign OPERADOR to the same user is rejected (T-18)` |
| T-19 | Elevation of privilege | Users, roles and menus (users service) and catalog writes (products service), as reached by `OPERADOR` | An `OPERADOR` lists users with their personal data, reads roles and menus in the users service, or edits catalog prices in products, although the brief limits that role to changing order status. A role granted more than the task needs exposes personal data and lets the operator change prices. | CWE-863: Incorrect Authorization. Authorization checks exist, but the roles they accept are broader than intended: `OPERADOR` passes checks that should admit only `ADMIN`. | Users: `OPERADOR` keeps only the authentication endpoints. Products: catalog writes require `ADMIN`. | `ms-users-nestjs/src/auth/guards/roles/roles.guard.ts`: `RolesGuard` (registered as `APP_GUARD` in `ms-users-nestjs/src/app.module.ts`), with `@Roles('ADMIN')` or `@Roles('ADMIN', 'CLIENTE')` on the `users`, `roles`, `user-roles`, `modulos` and `menus` handlers<br>`product-service/app/security/roles.py`: `PRODUCT_WRITE_ROLES`, `CATEGORY_WRITE_ROLES`, `PRODUCT_CATEGORY_WRITE_ROLES`, `ADMIN_ONLY`<br>`product-service/app/security/dependencies.py`: `require_roles` | `ms-users-nestjs/test/operator-access.e2e-spec.ts`: `every route of the service is classified`, and `forbids an operator on %s %s` for every users, roles, user-roles, modulos and menus route (403)<br>`product-service/tests/test_catalog_write_roles.py`: `test_operator_cannot_create_a_product`, `test_operator_cannot_update_a_product`, `test_operator_cannot_create_a_category`, `test_operator_cannot_manage_product_categories` (403)<br>e2e step 8; Postman `05 Abuse cases / OPERADOR cannot list users (T-19)` |
| T-20 | Elevation of privilege | Orders runtime artifact (jar and image) and the database reachable from it | `spring-boot-h2console` and `spring-boot-devtools` are packaged in the jar. The H2 console is off by default, but one property (`SPRING_H2_CONSOLE_ENABLED=true`) or a `spring-boot:run` session with devtools, which turns it on by default, exposes a web console that accepts arbitrary JDBC URLs, a known path to code execution. | CWE-489: Active Debug Code. Debug tooling shipped in a production artifact gives an attacker a powerful interface that was never meant to be reachable. | The H2 console, the H2 driver and devtools are removed from the dependencies, and a Maven Enforcer rule fails the build if any of them enters the dependency tree in any scope, so no property can switch the console on. | `order/pom.xml`: no `spring-boot-h2console`, H2 driver or `spring-boot-devtools` dependency; Enforcer rule `ban-development-tooling` (`bannedDependencies`, bound to `validate`) | `RuntimeSurfaceIntegrationTests#developmentToolingIsNotOnTheClasspath`: `org.h2.Driver`, the H2 console auto-configuration and devtools classes are absent<br>`RuntimeSurfaceIntegrationTests#theH2ConsoleIsNotServed`: 404<br>The Enforcer rule runs with `./mvnw verify` in the `orders:test` Nx target and fails the build when a banned artifact appears |
| T-21 | Elevation of privilege | `order_db` schema, triggers, procedures and foreign keys | A SQL injection or a compromised orders container, running with an account that holds every privilege on `order_db`, drops the foreign keys and triggers of T-06, T-11, T-17 and T-18 and silently disables the database-layer controls. | CWE-250: Execution with Unnecessary Privileges. The runtime needs only to read and write rows; holding DDL privileges lets a compromised or injected statement remove the protections themselves. | Flyway owns the schema and Hibernate runs with `ddl-auto: validate`, so the application never changes the schema and refuses to start on drift. Migrations run with a separate DDL account (`order_migrator`); the runtime account (`order_app`) holds only `SELECT`, `INSERT`, `UPDATE`, `DELETE` and `EXECUTE`. Routines are created `SQL SECURITY DEFINER`, so they keep working for `order_app`. | `order/src/main/resources/application.yaml`: `spring.jpa.hibernate.ddl-auto: validate`<br>`order/src/main/resources/db/migration/V1__baseline.sql` to `V9__reject_owner_status_changes.sql`<br>`order/docker/initdb/01-create-accounts.sh`: accounts `order_migrator` and `order_app`<br>`compose.yaml`: service `orders`, env `SPRING_DATASOURCE_USERNAME`, `SPRING_FLYWAY_USER` | `scripts/verify-order-db-privileges.sh` (run by the `compose` job in `.github/workflows/ci.yml`): as `order_app`, `DROP TRIGGER`, `ALTER TABLE`, `DROP PROCEDURE` and `DROP FOREIGN KEY` are denied, and triggers and foreign keys still fire<br>`SchemaMigrationTests#hibernateOnlyValidatesTheSchema`, `#flywayAppliesTheBaselineMigration`<br>`SchemaDriftStartupTests#theApplicationRefusesToStartWhenTheSchemaDriftsFromTheMapping`: the context fails to start with `SchemaManagementException` |

### 3.4 Risk ratings

Ratings use the method in section 2 and are the inherent risk before the
control. Add one row per threat when the matrix grows.

| ID | STRIDE category | Likelihood | Impact | Risk |
|----|-----------------|------------|--------|------|
| T-01 | Spoofing | 3 | 3 | High (9) |
| T-02 | Spoofing | 2 | 3 | High (6) |
| T-03 | Spoofing | 3 | 3 | High (9) |
| T-04 | Spoofing | 3 | 1 | Medium (3) |
| T-05 | Tampering | 3 | 3 | High (9) |
| T-06 | Tampering | 3 | 3 | High (9) |
| T-07 | Tampering | 3 | 3 | High (9) |
| T-08 | Tampering | 2 | 3 | High (6) |
| T-09 | Tampering | 3 | 3 | High (9) |
| T-10 | Tampering | 2 | 2 | Medium (4) |
| T-11 | Repudiation | 2 | 2 | Medium (4) |
| T-12 | Repudiation | 2 | 2 | Medium (4) |
| T-22 | Repudiation | 3 | 2 | High (6) |
| T-13 | Information disclosure | 3 | 2 | High (6) |
| T-14 | Information disclosure | 3 | 1 | Medium (3) |
| T-23 | Information disclosure | 2 | 3 | High (6) |
| T-15 | Denial of service | 3 | 2 | High (6) |
| T-16 | Denial of service | 3 | 3 | High (9) |
| T-24 | Denial of service | 2 | 2 | Medium (4) |
| T-17 | Elevation of privilege | 3 | 3 | High (9) |
| T-18 | Elevation of privilege | 2 | 3 | High (6) |
| T-19 | Elevation of privilege | 2 | 3 | High (6) |
| T-20 | Elevation of privilege | 1 | 3 | Medium (3) |
| T-21 | Elevation of privilege | 1 | 3 | Medium (3) |

### 3.5 Notes on the evidence

Places where the evidence is narrower than the control, kept so that nobody
reads more into a test than it proves.

- T-04: the pytest suite has no separate "late first message" case; a late
  message is covered by the silence timeout test.
- T-10: the headers apply per entrypoint, and the 404 that Traefik answers when
  no router matches (for example `/internal`) is not covered by a test.
- T-14: only the orders service has the generic error handler; users and
  products were not part of this control.
- T-15: the shipped rate limit (50 req/s) is exercised only through a lowered
  copy of the configuration.
- T-17: no single test walks the whole role by endpoint matrix; coverage is
  spread over the classes listed in the row.
- T-22: the correlation id reaches users and products on every outbound call
  of orders, but only the orders service and the users service apply the
  acceptance rule; the products service does not read `X-Request-Id`, and the
  gateway does not generate one, so an id exists only if the client sends it
  or orders creates it. The sanitizing of audit values (`AuditLog#value`) is
  covered by `AuditLogTests`, which feeds CR, LF and separators through a
  logged path.
- T-23: the tests prove the absence of secrets in the output of the flows they
  run (a creation, a status change, a 403, a 401 and two 503 answers), not in
  every possible code path.
- T-24: the tests lower the read timeout to 300 ms; the shipped values (3 s and
  5 s read) are configuration, not exercised by a test. A flood that fills the
  request threads is T-15, not this threat.
- T-20: the packaged jar is guarded by the Enforcer rule at build time; no test
  inspects the jar after it is built.

## 4. Coverage of the mandatory cases

| Case from the brief | Threats | Defense in depth |
|---------------------|---------|------------------|
| One user holding `CLIENTE` and `OPERADOR` approves its own order | T-18 | Users API + `users_db` trigger + orders own-order check + `order_db` trigger |
| User and products of an order must exist, checked by API and database | T-06, T-17 | `/auth/me` and product lookup + reference tables filled by stored procedures, foreign keys and triggers in `order_db` |
| Every product in an edited order is decremented in the real product database | T-09, T-08, T-16 | Products reservation API + `CHECK (stock >= 0)` + `stock_movements` |
| `OPERADOR` only changes order status and does nothing in users | T-19, T-17, T-18 | Users and products role checks + orders role matrix |
| `CLIENTE` creates orders from catalog products; `ADMIN` cannot create orders | T-17, T-05, T-06 | Orders role matrix + catalog pricing + `BEFORE INSERT ON orders` trigger |
| Websocket shows that orders decrement stock | T-09, T-04 | Post-commit `stock.updated` events on an authenticated, origin-checked socket |

The count per STRIDE category is in section 3.1.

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
users auth endpoints (`@nestjs/throttler`, `ms-users-nestjs/src/auth/auth.controller.ts`,
`login`: 5 attempts per 60 seconds; Postman `08 Brute force (run last) / Sixth failed login is throttled (CWE-307)`);
the gateway rate limit of T-15 adds an outer layer. It concerns the users
service rather than orders and is therefore not in the matrix.

The throttle key is the client address the gateway reports, not the address of
the connection. Behind the gateway every connection to users comes from the
Traefik container, so keying on it would put all clients in one bucket and let
one attacker lock everyone out of login (a denial of service through the
lockout itself). `compose.yaml` therefore sets `TRUST_PROXY: "1"` on the
users service: exactly one proxy hop is trusted, and the throttle (login and
`/api/v1/auth/me`) uses the address Traefik puts in `X-Forwarded-For`.
Traefik has no `forwardedHeaders.trustedIPs` configured (`api-gateway/traefik.yml`),
so it discards any `X-Forwarded-For` sent by the client and writes the real
peer address. Without `TRUST_PROXY` the header is ignored altogether, so a
client cannot dodge the throttle by changing it. `TRUST_PROXY` is parsed in
`ms-users-nestjs/src/config/trust-proxy.ts` (a numeric value is a hop count,
anything else a list of addresses or subnets; `true` is rejected because it
would trust the client). Tests: `ms-users-nestjs/test/login-throttle-proxy.e2e-spec.ts`
(two client addresses have separate budgets with `TRUST_PROXY=1`; a prepended
`X-Forwarded-For` value does not change the key),
`ms-users-nestjs/test/login-throttle-untrusted.e2e-spec.ts` (a different header
on every attempt does not escape the block without `TRUST_PROXY`),
`ms-users-nestjs/src/config/trust-proxy.spec.ts` (parsing and validation), and
`scripts/verify-login-throttle.sh` against the running stack (one blocked
client leaves another with 401, and a spoofed header does not escape the block).
Residual risk: clients that share one address (a NAT or a corporate proxy) still
share one budget, and a container on the compose network that connects to users
directly, bypassing the gateway, could choose its own `X-Forwarded-For`; users
publishes no port, so that needs a foothold inside the network.

## 6. Security principles

How the four principles required by the brief are applied. Each row names the
controls already described in the matrix; the last column gives the tests or
checks that exercise them. Paths follow the shortcuts of section 3.2.

| Principle | How it is applied here | Where | Test or check |
|-----------|------------------------|-------|---------------|
| Zero Trust (NIST SP 800-207): never trust a caller or a network position, verify every request | Every orders request is authenticated again by calling users `/auth/me` with the caller's bearer token; there is no cache and no fallback, so an unreachable users service gives 503, never access. The service does not read any identity header from the gateway, so being behind the gateway grants nothing. Ownership is checked per order on every read and write, and a non-owner gets 404. Answers from users and products are validated (user id equal to the one asked, no unrequested or repeated products, no negative prices) and an invalid answer fails the request. Internal endpoints require `X-Service-Token`, are compared in constant time, and the gateway has no route for `/internal`. | `security/UsersServiceAuthenticationFilter.java`, `security/UsersClient.java`, `security/SecurityConfig.java`<br>`service/impl/OrderServiceImpl.java`: `findById`, `requireStatusChangeAllowed`<br>`client/UsersDirectoryClient.java`, `client/ProductsClient.java`<br>`api-gateway/routes.yml` (forward auth middleware `auth`; no `/internal` router)<br>`ms-users-nestjs/src/auth/guards/service-token/service-token.guard.ts`, `product-service/app/security/service_token.py` | `AuthenticationSecurityTests#unreachableUsersYieldsA503Json`, `#usersAnswering401YieldsA401Json`<br>`OrderReadIntegrationTests#aClientGets404ForSomeoneElsesOrder`<br>`UsersDirectoryClientTests#anAnswerForADifferentUserIsAnInvalidUpstreamAnswer`, `ProductsClientTests#anAnswerThatRepeatsAProductIsRejected`<br>`api-gateway/test/cases/internal.sh`, `api-gateway/test/cases/auth.sh`<br>T-01, T-02, T-06 and T-13 in section 3.3 |
| Least privilege | Roles: only `CLIENTE` creates and edits its own `PENDING` orders, only `OPERADOR` changes status and never on its own orders, `ADMIN` manages users and catalog but cannot create orders or change status; `OPERADOR` has nothing in users beyond authentication. In the database the runtime account `order_app` holds only `SELECT`, `INSERT`, `UPDATE`, `DELETE` and `EXECUTE` on `order_db`; schema changes belong to `order_migrator`, which only Flyway uses. The service containers run as a non-root user. | `security/SecurityConfig.java`: `securityFilterChain`<br>`order/docker/initdb/01-create-accounts.sh`<br>`compose.yaml`: service `orders`, env `SPRING_DATASOURCE_USERNAME`, `SPRING_FLYWAY_USER`<br>`order/Dockerfile`, `product-service/Dockerfile`, `ms-users-nestjs/Dockerfile` (`USER`)<br>`product-service/app/security/roles.py` | `OrderCreationAuthorizationTests#adminGets403Json`, `#operadorGets403Json`<br>`OrderStatusIntegrationTests#clientsAndAdminsCannotChangeTheStatus`, `#anOperatorCannotChangeTheStatusOfAnOrderTheyOwn`<br>`ms-users-nestjs/test/operator-access.e2e-spec.ts`<br>`scripts/verify-order-db-privileges.sh` (run by the `compose` job of CI)<br>T-17, T-19 and T-21 in section 3.3 |
| Shift Left (NIST SP 800-218, practice PW.8 on testing executable code) | Security rules are tests that run before merge, not checks done after release. The CI workflow runs on every pull request to `main` and on every push to `main`: the `test` job runs `nx affected -t test` for the four services, and the `compose` job builds the stack and runs the seed check, the privilege check, the end-to-end scenario and the Postman collection. A Maven Enforcer rule fails the orders build if debug tooling enters the dependency tree, and `ddl-auto: validate` makes the service refuse to start on schema drift. Not covered: there is no static analysis or dependency scanning step in the workflow. | `.github/workflows/ci.yml` (jobs `test` and `compose`)<br>`nx.json`, `*/project.json`<br>`order/pom.xml`: Enforcer rule `ban-development-tooling`<br>`scripts/verify-seed.sh`, `scripts/verify-order-db-privileges.sh` | The workflow itself: a failing test, script or collection blocks the pull request<br>`RuntimeSurfaceIntegrationTests#developmentToolingIsNotOnTheClasspath`<br>`SchemaDriftStartupTests#theApplicationRefusesToStartWhenTheSchemaDriftsFromTheMapping`<br>[testing.md](testing.md) lists every suite |
| Defense in depth | A rule is enforced in more than one layer, each on its own: gateway (forward auth, rate limit, body limit, headers), orders service (authentication, role matrix, ownership, state machine, validation of upstream answers), and `order_db` (foreign keys, CHECK constraints, triggers, stored procedures), with compensation of the stock reservation when a later step fails. Detection is a layer as well: every request has a correlation id (`X-Request-Id`, validated, echoed, written on each log line and forwarded to users and products), audit lines record actor, order and outcome for changes and denials, and the logs never contain bearer tokens or service tokens. The mandatory cases of section 4 list the layers per rule. | `api-gateway/routes.yml`<br>`security/SecurityConfig.java`, `service/impl/OrderServiceImpl.java`<br>`order/src/main/resources/db/migration/V2__reference_tables.sql` to `V9__reject_owner_status_changes.sql`<br>`logging/RequestIdFilter.java`, `logging/AuditLog.java`, `client/RequestIdInterceptor.java` | Database layer reached around the API: `OrderStatusTransitionTests#forbiddenTransitionsAreRejected`, `AmountInvariantsTests#subtotalThatIsNotPriceTimesQuantityIsRejected`, `OrderUserTriggersTests#orderForNonClientUserIsRejected`<br>`OrderCreationRollbackIntegrationTests#aFailureAfterTheOrderRowIsWrittenLeavesNoPartialOrder`<br>`RequestIdIntegrationTests#everyOutboundCallCarriesTheIncomingRequestId`<br>`AuditLogIntegrationTests#aStatusChangeIsAuditedWithTheTransition`<br>`LogSecretsIntegrationTests#aCreationAndAStatusChangeNeverLogTheBearerOrTheServiceTokens`<br>T-22 and T-23 in section 3.3 |

## Appendix A. CWE reference

Each entry was checked on 2026-12-10 against its page on cwe.mitre.org. The
mapping usage is the value in the page's "Vulnerability Mapping Notes" section.

| CWE | Name | Abstraction | Mapping usage | URL |
|-----|------|-------------|---------------|-----|
| CWE-117 | Improper Output Neutralization for Logs | Base | ALLOWED | https://cwe.mitre.org/data/definitions/117.html |
| CWE-209 | Generation of Error Message Containing Sensitive Information | Base | ALLOWED | https://cwe.mitre.org/data/definitions/209.html |
| CWE-223 | Omission of Security-relevant Information | Base | ALLOWED | https://cwe.mitre.org/data/definitions/223.html |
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
| CWE-532 | Insertion of Sensitive Information into Log File | Base | ALLOWED | https://cwe.mitre.org/data/definitions/532.html |
| CWE-639 | Authorization Bypass Through User-Controlled Key | Base | ALLOWED | https://cwe.mitre.org/data/definitions/639.html |
| CWE-770 | Allocation of Resources Without Limits or Throttling | Base | ALLOWED | https://cwe.mitre.org/data/definitions/770.html |
| CWE-772 | Missing Release of Resource after Effective Lifetime | Base | ALLOWED | https://cwe.mitre.org/data/definitions/772.html |
| CWE-778 | Insufficient Logging | Base | ALLOWED | https://cwe.mitre.org/data/definitions/778.html |
| CWE-798 | Use of Hard-coded Credentials | Base | ALLOWED-WITH-REVIEW | https://cwe.mitre.org/data/definitions/798.html |
| CWE-841 | Improper Enforcement of Behavioral Workflow | Class | ALLOWED | https://cwe.mitre.org/data/definitions/841.html |
| CWE-862 | Missing Authorization | Class | ALLOWED-WITH-REVIEW | https://cwe.mitre.org/data/definitions/862.html |
| CWE-863 | Incorrect Authorization | Class | ALLOWED-WITH-REVIEW | https://cwe.mitre.org/data/definitions/863.html |
| CWE-1021 | Improper Restriction of Rendered UI Layers or Frames | Base | ALLOWED | https://cwe.mitre.org/data/definitions/1021.html |
| CWE-1088 | Synchronous Access of Remote Resource without Timeout | Base | ALLOWED | https://cwe.mitre.org/data/definitions/1088.html |
| CWE-1284 | Improper Validation of Specified Quantity in Input | Base | ALLOWED | https://cwe.mitre.org/data/definitions/1284.html |
| CWE-1385 | Missing Origin Validation in WebSockets | Variant | ALLOWED | https://cwe.mitre.org/data/definitions/1385.html |

CWE-117, CWE-223, CWE-532 and CWE-1088 were checked on 2026-12-10 against the
CWE catalog extract and their pages. CWE-1088 and CWE-532 have catalog status
Incomplete; the rest are Draft. All four are Base with usage ALLOWED.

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

- CWE-223 and CWE-117 for T-22: CWE-778 is the child of CWE-223 and is used
  by T-11 and T-12 for events that are not recorded. T-22 is about records
  that exist but cannot be tied to the request that caused them, so the
  parent describes it better: information needed to identify the source of an
  action is omitted. CWE-117 is named in the row for the forged log lines that
  an unchecked request id would allow.
- CWE-1088 for T-24: it names the missing timeout on a synchronous remote call,
  which is the cause. CWE-400 is DISCOURAGED and CWE-770 (T-15) is about caps
  on what a caller may ask for.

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
