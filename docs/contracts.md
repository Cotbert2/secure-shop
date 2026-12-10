# Cross-service contracts

This document freezes the interfaces between the users, products and orders
services and the API gateway. Every service codes and tests against these
contracts, so they can be built in parallel with stubs.

## 1. Identity

- Public requests carry `Authorization: Bearer <access token>`, issued by the
  users service at `POST /api/v1/auth/login`.
- The JWT carries no roles (`sub`, `username`, `tokenVersion`, `typ`). Every
  service resolves the caller by calling the users service:

  `GET {USER_SERVICE_URL}/api/v1/auth/me` with the same `Authorization` header.

  | Users response        | Caller gets |
  |-----------------------|-------------|
  | 200 (body below)      | continues   |
  | 401                   | 401         |
  | timeout / unreachable | 503         |

  ```json
  { "userId": "uuid", "username": "jdoe", "email": "jdoe@example.com", "roles": ["CLIENTE"] }
  ```

- Roles: `ADMIN`, `CLIENTE`, `OPERADOR`. A user can never hold `CLIENTE` and
  `OPERADOR` at the same time (enforced by the users API and by a trigger in
  `users_db`).

## 2. Service-to-service authentication

- Internal endpoints live under `/internal/v1/...`. The gateway never routes
  them; they are reachable only inside the compose network.
- The caller sends `X-Service-Token: <token>`. Each callee owns its own token:

  | Callee   | Accepts env var          | Held by |
  |----------|--------------------------|---------|
  | users    | `USERS_SERVICE_TOKEN`    | orders  |
  | products | `PRODUCTS_SERVICE_TOKEN` | orders  |

- Tokens are compared in constant time. A missing or wrong token returns 401
  with a generic body. If the callee has no token configured, every internal
  request is rejected with 401.

## 3. Users internal API

`GET /internal/v1/users/{userId}`

- 200: `{ "userId": "uuid", "active": true, "roles": ["CLIENTE"] }`
- 404: the user does not exist or is soft-deleted.

## 4. Products internal API

Decimal amounts are JSON strings with two decimals (`"12.50"`).

### 4.1 Lookup

`GET /internal/v1/products?ids=<uuid>,<uuid>` (1 to 100 ids)

- 200:

  ```json
  { "items": [ { "productId": "uuid", "sku": "SKU-1", "name": "Mouse", "unitPrice": "12.50", "stock": 7, "active": true } ] }
  ```

  Unknown ids are absent from `items`. A soft-deleted product is reported with
  `"active": false`.

### 4.2 Stock reservation

`PUT /internal/v1/stock/reservations/{orderId}`

```json
{ "items": [ { "productId": "uuid", "quantity": 2 } ] }
```

- Sets the reservation of `orderId` to exactly these quantities (0 to 100
  items, unique `productId`, `quantity` from 1 to 100). An empty list releases
  everything the order holds.
- The service computes the delta against the stored reservation for each
  product and applies every delta in one database transaction. A positive delta
  uses a conditional update (`stock = stock - :delta WHERE stock >= :delta`).
  Either every delta is applied or none is.
- Idempotent: repeating the same body changes nothing.
- Negative deltas (releases) are always accepted, even for inactive products.
  Positive deltas require an active product.
- Every applied delta writes a stock movement row and, after commit, publishes
  a `stock.updated` websocket event.

| Status | Body |
|--------|------|
| 200 | `{ "orderId": "uuid", "items": [ { "productId", "sku", "name", "unitPrice", "quantity", "stock" } ] }` (`stock` is the remaining stock) |
| 409 | `{ "code": "INSUFFICIENT_STOCK", "productIds": ["uuid"] }`, nothing applied |
| 422 | `{ "code": "PRODUCT_UNAVAILABLE", "productIds": ["uuid"] }`, unknown or inactive product, nothing applied |
| 401 | missing or wrong service token |

## 5. Stock websocket

- Endpoint: `/ws/stock` on the products service. The gateway exposes the same
  path.
- If the `Origin` header is present it must be in `WS_ALLOWED_ORIGINS`;
  otherwise the handshake is refused.
- Within 5 seconds the client sends
  `{ "type": "auth", "token": "<access token>" }`. The token is validated
  through `/api/v1/auth/me`. On success the server replies
  `{ "type": "auth.ok" }`. On failure or timeout it closes with code 1008.
  Tokens never travel in the URL.
- Event sent to authenticated clients after every applied stock delta:

  ```json
  { "type": "stock.updated", "productId": "uuid", "sku": "SKU-1", "stock": 5, "at": "2026-12-10T12:00:00Z" }
  ```

## 6. Orders public API

Base path `/api/v1/orders`. Every endpoint requires a bearer token.

| Endpoint | CLIENTE | OPERADOR | ADMIN |
|----------|---------|----------|-------|
| `POST /api/v1/orders` | creates for self | 403 | 403 |
| `GET /api/v1/orders` | own orders only | all | all |
| `GET /api/v1/orders/{id}` | own (404 otherwise) | any | any |
| `PATCH /api/v1/orders/{id}/status` | 403 | allowed, except on own orders | 403 |
| `PUT /api/v1/orders/{id}` | own, `PENDING` only | 403 | 403 |
| `POST /api/v1/orders/{id}/items` | own, `PENDING` only | 403 | 403 |
| `PATCH /api/v1/orders/{id}/items/{itemId}` | own, `PENDING` only | 403 | 403 |
| `DELETE /api/v1/orders/{id}/items/{itemId}` | own, `PENDING` only | 403 | 403 |
| `DELETE /api/v1/orders/{id}` | own, `PENDING` only | 403 | 403 |

Create and replace body:

```json
{ "observations": "optional, max 500", "items": [ { "productId": "uuid", "quantity": 2 } ] }
```

- 1 to 100 items, unique `productId`, `quantity` from 1 to 100.
- Unknown properties are rejected with 400. The owner (`userId`), prices, SKU
  and product names are never accepted from the client: the owner comes from
  `/auth/me` and the product data from the products internal API.
- Page size on listings is capped at 50.

Status body: `{ "status": "CONFIRMED" }`. Allowed transitions:

| From | To |
|------|----|
| `PENDING` | `CONFIRMED`, `CANCELLED` |
| `CONFIRMED` | `COMPLETED`, `CANCELLED` |

Any other transition returns 409. `CANCELLED` and soft delete release the
order's stock reservation.

Order response:

```json
{
  "id": "uuid", "userId": "uuid", "status": "PENDING", "observations": null,
  "total": "25.00", "version": 0, "createdAt": "...", "updatedAt": "...",
  "items": [ { "id": "uuid", "productId": "uuid", "productSku": "SKU-1", "productName": "Mouse", "unitPrice": "12.50", "quantity": 2, "subtotal": "25.00" } ]
}
```

Errors use `{ "status", "error", "message", "path", "timestamp" }`. A 5xx never
exposes exception details.

Health: `GET /actuator/health` on the orders service (public, no details). The
gateway exposes it as `/api/v1/health/orders`.

## 7. Database-layer rules

### order_db (MySQL)

- `ref_users(user_id CHAR(36) PK, active BOOLEAN, is_client BOOLEAN, registered_at)`
- `ref_products(product_id CHAR(36) PK, sku VARCHAR(50), active BOOLEAN, registered_at)`
- Upsert procedures: `sp_register_user_ref(p_user_id, p_active, p_is_client)`
  and `sp_register_product_ref(p_product_id, p_sku, p_active)`.
- Foreign keys: `orders.user_id -> ref_users.user_id` and
  `order_items.product_id -> ref_products.product_id`.
- `BEFORE INSERT ON orders`: the referenced user must be active and a client,
  otherwise `SIGNAL SQLSTATE '45000'`.
- `BEFORE INSERT` and `BEFORE UPDATE ON order_items`: the referenced product
  must be active, otherwise `SIGNAL SQLSTATE '45000'`.
- `orders.updated_by CHAR(36) NULL` holds the acting user. `AFTER UPDATE ON
  orders`, when the status changes, inserts a row into
  `order_status_history(id, order_id, from_status, to_status, changed_by, changed_at)`.
- `BEFORE UPDATE ON orders` (`trg_orders_bu_validate`): the owner
  (`user_id`) cannot change; the status can only follow `PENDING -> CONFIRMED |
  CANCELLED` and `CONFIRMED -> COMPLETED | CANCELLED`; and when the status
  changes, `updated_by` must be present and different from the owner,
  otherwise `SIGNAL SQLSTATE '45000'`. Soft delete and item edits do not
  change the status, so they are not affected.
- The orders service calls the procedures only after validating the user
  through `/auth/me` and the products through the internal lookup.

### users_db (PostgreSQL)

- A trigger on `user_roles` rejects any row that would leave a user with both
  `CLIENTE` and `OPERADOR` (`check_violation`).

### product_db (PostgreSQL)

- `CHECK (stock >= 0)` on `products`.
- `stock_reservations(order_id, product_id, quantity)` stores the current
  reservation per order and product (`quantity > 0`, primary key on both ids).
- `stock_movements(id, product_id, order_id, delta, stock_after, created_at)`
  records every applied delta.

## 8. Environment variables

| Variable | Used by | Notes |
|----------|---------|-------|
| `USERS_SERVICE_TOKEN` | users, orders | at least 32 characters |
| `PRODUCTS_SERVICE_TOKEN` | products, orders | at least 32 characters |
| `USER_SERVICE_URL` | products, orders | `http://users:3001` |
| `PRODUCT_SERVICE_URL` | orders | `http://products:8000` |
| `WS_ALLOWED_ORIGINS` | products | comma separated |

## 9. Nx projects

| Project | Folder | Targets |
|---------|--------|---------|
| `users` | `ms-users-nestjs` | `build`, `lint`, `test` (unit and Postgres-backed e2e) |
| `products` | `product-service` | `test` (pytest on Python 3.12 through uv, Postgres container) |
| `orders` | `order` | `build`, `test` (`./mvnw verify`, MySQL container) |
| `gateway` | `api-gateway` | `test` (Traefik against stub backends) |
| `frontend` | `sakai-react` | `build`, `lint` |
| `e2e` | `e2e` | `e2e` (acceptance scenario against the running compose stack) |

Docker images never depend on Nx: `docker compose up` works without Node or Nx
installed on the host.
