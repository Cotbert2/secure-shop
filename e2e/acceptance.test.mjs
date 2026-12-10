// Acceptance scenario for the SecureShop stack (outer loop of double-loop TDD).
//
// It drives the public gateway only and follows docs/contracts.md. The test
// cases share state and MUST run in order: each one builds on the previous.
// Zero dependencies: Node 24 global fetch, WebSocket and node:test.
//
// Environment overrides:
//   E2E_BASE_URL            gateway URL (default http://127.0.0.1:8088)
//   E2E_ADMIN_USER / E2E_ADMIN_PASSWORD
//   E2E_OPERATOR_USER / E2E_OPERATOR_PASSWORD
//   E2E_TIMEOUT_MS          per-request timeout (default 10000)

import assert from 'node:assert/strict';
import { after, before, describe, it } from 'node:test';
import { randomInt, randomUUID } from 'node:crypto';

const BASE_URL = (process.env.E2E_BASE_URL ?? 'http://127.0.0.1:8088').replace(/\/+$/, '');
const WS_URL = `${BASE_URL.replace(/^http/, 'ws')}/ws/stock`;
const REQUEST_TIMEOUT_MS = Number(process.env.E2E_TIMEOUT_MS ?? 10_000);
const EVENT_TIMEOUT_MS = 10_000;

const ADMIN = {
  identifier: process.env.E2E_ADMIN_USER ?? 'jperez',
  password: process.env.E2E_ADMIN_PASSWORD ?? 'ClaveSegura2026!',
};
const OPERATOR = {
  identifier: process.env.E2E_OPERATOR_USER ?? 'amendoza',
  password: process.env.E2E_OPERATOR_PASSWORD ?? 'ClaveSegura2026!',
};

// ---------------------------------------------------------------- helpers

async function http(method, path, { token, body } = {}) {
  const headers = { Accept: 'application/json' };
  if (token) headers.Authorization = `Bearer ${token}`;
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  let response;
  try {
    response = await fetch(`${BASE_URL}${path}`, {
      method,
      headers,
      body: body === undefined ? undefined : JSON.stringify(body),
      signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS),
    });
  } catch (error) {
    throw new Error(`${method} ${BASE_URL}${path} failed: ${error.cause?.code ?? error.name}: ${error.message}`);
  }
  const text = await response.text();
  let json;
  try {
    json = text ? JSON.parse(text) : undefined;
  } catch {
    json = undefined;
  }
  return { status: response.status, body: json, text };
}

function expectStatus(response, expected, label) {
  assert.equal(
    response.status,
    expected,
    `${label}: expected HTTP ${expected}, got ${response.status} with body ${response.text.slice(0, 300)}`,
  );
}

async function login({ identifier, password }) {
  const response = await http('POST', '/api/v1/auth/login', { body: { identifier, password } });
  expectStatus(response, 200, `login ${identifier}`);
  assert.ok(
    response.body?.accessToken,
    `login ${identifier}: no accessToken in response (is EMAIL_MFA_ENABLED on?): ${response.text.slice(0, 200)}`,
  );
  return { token: response.body.accessToken, user: response.body.user };
}

// Decimal strings such as "12.50" are compared as integer cents.
function toCents(value) {
  const match = /^(\d+)(?:\.(\d{1,2}))?$/.exec(String(value));
  assert.ok(match, `not a decimal amount: ${value}`);
  return Number(match[1]) * 100 + Number((match[2] ?? '').padEnd(2, '0') || 0);
}

function digits(length) {
  let out = '';
  for (let i = 0; i < length; i += 1) out += String(randomInt(10));
  return out;
}

function randomLetters(length) {
  let out = '';
  for (let i = 0; i < length; i += 1) out += String.fromCharCode(97 + randomInt(26));
  return out;
}

function need(value, name) {
  assert.ok(value !== undefined && value !== null, `missing "${name}": a previous test case did not complete`);
  return value;
}

// Websocket client that buffers every message so no event is lost between steps.
class StockSocket {
  constructor() {
    this.messages = [];
    this.waiters = [];
    this.socket = undefined;
  }

  open(timeoutMs = 10_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.close();
        reject(new Error(`websocket ${WS_URL} did not open within ${timeoutMs} ms`));
      }, timeoutMs);
      let socket;
      try {
        socket = new WebSocket(WS_URL);
      } catch (error) {
        clearTimeout(timer);
        reject(error);
        return;
      }
      this.socket = socket;
      socket.addEventListener('open', () => {
        clearTimeout(timer);
        resolve();
      });
      socket.addEventListener('error', () => {
        clearTimeout(timer);
        reject(new Error(`websocket ${WS_URL} failed to connect`));
      });
      socket.addEventListener('close', (event) => {
        this.messages.push({ type: '__closed', code: event.code });
        this.#notify();
      });
      socket.addEventListener('message', (event) => {
        try {
          this.messages.push(JSON.parse(String(event.data)));
        } catch {
          this.messages.push({ type: '__unparsable', raw: String(event.data) });
        }
        this.#notify();
      });
    });
  }

  send(payload) {
    this.socket.send(JSON.stringify(payload));
  }

  #notify() {
    for (const waiter of this.waiters.splice(0)) waiter();
  }

  // Resolves with the first buffered message matching the predicate.
  async waitFor(predicate, description, timeoutMs = EVENT_TIMEOUT_MS) {
    const deadline = Date.now() + timeoutMs;
    for (;;) {
      const found = this.messages.find(predicate);
      if (found) return found;
      const closed = this.messages.find((m) => m.type === '__closed');
      assert.ok(!closed, `websocket closed (code ${closed?.code}) while waiting for ${description}`);
      const remaining = deadline - Date.now();
      assert.ok(remaining > 0, `timed out after ${timeoutMs} ms waiting for ${description}`);
      await new Promise((resolve) => {
        const timer = setTimeout(resolve, remaining);
        this.waiters.push(() => {
          clearTimeout(timer);
          resolve();
        });
      });
    }
  }

  close() {
    try {
      this.socket?.close();
    } catch {
      // already closed
    }
  }
}

// ------------------------------------------------------------- scenario

describe('SecureShop acceptance scenario', { concurrency: false }, () => {
  const state = {};
  const stock = new StockSocket();

  before(() => {
    // Hard stop so a hung socket can never keep the runner alive.
    const guard = setTimeout(() => {
      stock.close();
      process.exit(1);
    }, 110_000);
    guard.unref();
  });

  after(() => {
    stock.close();
  });

  it('1. rejects unauthenticated orders and hides internal endpoints at the gateway', async () => {
    const orders = await http('GET', '/api/v1/orders');
    expectStatus(orders, 401, 'GET /api/v1/orders without token');

    const internal = await http('GET', `/internal/v1/products?ids=${randomUUID()}`);
    expectStatus(internal, 404, 'GET /internal/v1/products through the gateway');
  });

  it('2. admin creates a brand-new user and assigns the CLIENTE role', async () => {
    state.admin = await login(ADMIN);
    assert.ok(state.admin.user.roles.includes('ADMIN'), `${ADMIN.identifier} is not ADMIN`);

    const roles = await http('GET', '/api/v1/roles?page=1&limit=100', { token: state.admin.token });
    expectStatus(roles, 200, 'GET /api/v1/roles');
    const byName = Object.fromEntries(roles.body.data.map((role) => [role.rol, role.id]));
    assert.ok(byName.CLIENTE && byName.OPERADOR, 'roles CLIENTE and OPERADOR must exist');
    state.roleIds = byName;

    // Names only accept letters for the generated username; the rest is random for uniqueness.
    const suffix = randomLetters(8);
    state.newUser = {
      cedula: digits(10),
      nombres: `Acceptance ${suffix}`,
      apellidos: `Tester ${suffix}`,
      fechaNacimiento: '1995-01-01',
      email: `e2e-${randomUUID()}@example.com`,
      telefono: `09${digits(8)}`,
      // The users service has no password field on create: the initial password is the cedula.
    };
    const created = await http('POST', '/api/v1/users', { token: state.admin.token, body: state.newUser });
    expectStatus(created, 201, 'POST /api/v1/users');
    assert.ok(created.body.id && created.body.username, 'created user must expose id and username');
    state.newUser.id = created.body.id;
    state.newUser.username = created.body.username;

    const assigned = await http('POST', '/api/v1/user-roles', {
      token: state.admin.token,
      body: { userId: state.newUser.id, roleId: state.roleIds.CLIENTE },
    });
    assert.ok(
      assigned.status === 200 || assigned.status === 201,
      `assign CLIENTE: expected 2xx, got ${assigned.status}: ${assigned.text.slice(0, 300)}`,
    );
  });

  it('3. admin cannot assign OPERADOR to a CLIENTE user (409)', async () => {
    const response = await http('POST', '/api/v1/user-roles', {
      token: need(state.admin, 'admin').token,
      body: { userId: need(state.newUser, 'newUser').id, roleId: need(state.roleIds, 'roleIds').OPERADOR },
    });
    expectStatus(response, 409, 'assign OPERADOR to a CLIENTE');
  });

  it('4. the new client logs in and authenticates on the stock websocket', async () => {
    const user = need(state.newUser, 'newUser');
    state.client = await login({ identifier: user.username, password: user.cedula });
    assert.deepEqual(state.client.user.roles, ['CLIENTE']);

    await stock.open();
    stock.send({ type: 'auth', token: state.client.token });
    await stock.waitFor((m) => m.type === 'auth.ok', 'auth.ok');
  });

  it('5. the client creates an order priced by the server', async () => {
    const client = need(state.client, 'client');

    const me = await http('GET', '/api/v1/auth/me', { token: client.token });
    expectStatus(me, 200, 'GET /api/v1/auth/me (client)');
    state.clientId = me.body.userId;
    assert.ok(state.clientId, 'auth/me must return userId');

    // Products with stock above 99 are skipped so "quantity > stock" stays a valid request (max 100).
    const listing = await http('GET', '/api/v1/products?page=1&limit=100', { token: client.token });
    expectStatus(listing, 200, 'GET /api/v1/products');
    const product = listing.body.find((p) => p.estado !== false && p.stock >= 3 && p.stock <= 99);
    assert.ok(product, 'the catalogue needs an active product with 3 <= stock <= 99');
    state.product = { id: product.id, sku: product.sku, price: product.precio_venta, stockBefore: product.stock };

    const created = await http('POST', '/api/v1/orders', {
      token: client.token,
      body: { observations: 'e2e acceptance', items: [{ productId: state.product.id, quantity: 2 }] },
    });
    expectStatus(created, 201, 'POST /api/v1/orders');
    state.order = created.body;
    assert.equal(state.order.userId, state.clientId, 'order owner must come from auth/me');
    assert.equal(state.order.status, 'PENDING');
    assert.equal(state.order.items.length, 1);
    const [item] = state.order.items;
    assert.equal(item.productId, state.product.id);
    assert.equal(item.quantity, 2);
    assert.equal(toCents(item.unitPrice), toCents(state.product.price), 'unitPrice must equal the product price');
    assert.equal(toCents(state.order.total), 2 * toCents(state.product.price), 'total must equal 2 x price');
  });

  it('6. the stock decreased by exactly 2 and a stock.updated event was broadcast', async () => {
    const { product } = state;
    need(product, 'product');
    const after = await http('GET', `/api/v1/products/${product.id}`, { token: state.client.token });
    expectStatus(after, 200, 'GET product after order');
    assert.equal(after.body.stock, product.stockBefore - 2);

    const event = await stock.waitFor(
      (m) => m.type === 'stock.updated' && m.productId === product.id && m.stock === product.stockBefore - 2,
      `stock.updated for ${product.id} with stock ${product.stockBefore - 2}`,
    );
    assert.equal(event.sku, product.sku);
    assert.ok(event.at, 'stock.updated must carry a timestamp');
  });

  it('7. rejects an owner in the body (400), an unknown product (422) and excess quantity (409)', async () => {
    const { token } = need(state.client, 'client');
    const product = need(state.product, 'product');

    const withOwner = await http('POST', '/api/v1/orders', {
      token,
      body: { userId: randomUUID(), items: [{ productId: product.id, quantity: 1 }] },
    });
    expectStatus(withOwner, 400, 'order with userId in the body');

    const unknown = await http('POST', '/api/v1/orders', {
      token,
      body: { items: [{ productId: randomUUID(), quantity: 1 }] },
    });
    expectStatus(unknown, 422, 'order with an unknown productId');

    const current = await http('GET', `/api/v1/products/${product.id}`, { token });
    expectStatus(current, 200, 'GET product before the oversized order');
    const tooMany = await http('POST', '/api/v1/orders', {
      token,
      body: { items: [{ productId: product.id, quantity: current.body.stock + 1 }] },
    });
    expectStatus(tooMany, 409, 'order above the available stock');
  });

  it('8. admin cannot create orders (403); operator is not allowed to list users (403) but can read /me', async () => {
    const product = need(state.product, 'product');
    const adminOrder = await http('POST', '/api/v1/orders', {
      token: need(state.admin, 'admin').token,
      body: { items: [{ productId: product.id, quantity: 1 }] },
    });
    expectStatus(adminOrder, 403, 'admin creating an order');

    state.operator = await login(OPERATOR);
    assert.deepEqual(state.operator.user.roles, ['OPERADOR'], `${OPERATOR.identifier} must be OPERADOR only`);

    const users = await http('GET', '/api/v1/users', { token: state.operator.token });
    expectStatus(users, 403, 'operator GET /api/v1/users');

    const me = await http('GET', '/api/v1/auth/me', { token: state.operator.token });
    expectStatus(me, 200, 'operator GET /api/v1/auth/me');
  });

  it('9. operator confirms the order and the client can no longer edit its items (409)', async () => {
    const order = need(state.order, 'order');
    const confirmed = await http('PATCH', `/api/v1/orders/${order.id}/status`, {
      token: need(state.operator, 'operator').token,
      body: { status: 'CONFIRMED' },
    });
    expectStatus(confirmed, 200, 'operator PENDING -> CONFIRMED');
    assert.equal(confirmed.body.status, 'CONFIRMED');

    const edit = await http('PATCH', `/api/v1/orders/${order.id}/items/${order.items[0].id}`, {
      token: state.client.token,
      body: { quantity: 1 },
    });
    expectStatus(edit, 409, 'client editing an item of a CONFIRMED order');
  });

  it('10. operator cancels the order and the stock returns to its original value', async () => {
    const order = need(state.order, 'order');
    const product = need(state.product, 'product');
    const cancelled = await http('PATCH', `/api/v1/orders/${order.id}/status`, {
      token: need(state.operator, 'operator').token,
      body: { status: 'CANCELLED' },
    });
    expectStatus(cancelled, 200, 'operator CONFIRMED -> CANCELLED');
    assert.equal(cancelled.body.status, 'CANCELLED');

    const restored = await http('GET', `/api/v1/products/${product.id}`, { token: state.client.token });
    expectStatus(restored, 200, 'GET product after cancellation');
    assert.equal(restored.body.stock, product.stockBefore, 'stock must return to the value recorded in step 5');
  });
});
