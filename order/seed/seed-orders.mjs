// Idempotent sample-orders seed for SecureShop.
//
// It talks to the public API only, so every invariant of the real services
// applies: reference users, stored procedures, triggers, stock reservations in
// the products service, stock movements and the status history.
//
// Plain Node 24 (global fetch), no dependencies. Run order: users-seed first
// (roles and demo accounts), products first start (catalog), then this script.
//
// Environment:
//   SEED_GATEWAY_URL     base URL for orders and products (default http://gateway:8088)
//   SEED_AUTH_URL        base URL used ONLY for the three logins (default: SEED_GATEWAY_URL).
//                        compose points it at http://users:3001 so the logins are throttled
//                        under the seed container's own address instead of the gateway's
//                        (see the comment on orders-seed in compose.yaml).
//   SEED_PASSWORD        password of the demo accounts (default ClaveSegura2026!)
//   ORDERS_ENABLE_SEED   set to false to exit immediately without doing anything
//   SEED_TIMEOUT_MS      total readiness budget (default 180000)
//
// Idempotency: the operator lists all orders; if any observation starts with "Seed:" the
// seed already ran and nothing is changed.
//
// Exit codes: 0 seeded or nothing to do, 1 failure (the message says which step).

const GATEWAY_URL = (process.env.SEED_GATEWAY_URL ?? 'http://gateway:8088').replace(/\/+$/, '');
const AUTH_URL = (process.env.SEED_AUTH_URL ?? GATEWAY_URL).replace(/\/+$/, '');
const PASSWORD = process.env.SEED_PASSWORD ?? 'ClaveSegura2026!';
const READINESS_BUDGET_MS = Number(process.env.SEED_TIMEOUT_MS ?? 180_000);
const REQUEST_TIMEOUT_MS = 15_000;
const RETRY_DELAY_MS = 3_000;

const CLIENTS = ['cvega', 'mgomez'];
const OPERATOR = 'amendoza';

// Sample orders. Products are looked up by SKU; stock is only ever reserved
// through POST /orders. PROD-001 is left untouched on purpose.
// transitions are applied by the operator, in order.
const PLAN = [
  {
    owner: 'cvega',
    observations: 'Seed: peripherals bundle, confirmed',
    items: [
      { sku: 'PROD-002', quantity: 2 },
      { sku: 'PROD-003', quantity: 1 },
    ],
    transitions: ['CONFIRMED'],
  },
  {
    owner: 'cvega',
    observations: 'Seed: storage upgrade, awaiting confirmation',
    items: [{ sku: 'PROD-005', quantity: 1 }],
    transitions: [],
  },
  {
    owner: 'mgomez',
    observations: 'Seed: network and mouse, delivered',
    items: [
      { sku: 'PROD-004', quantity: 1 },
      { sku: 'PROD-002', quantity: 1 },
    ],
    transitions: ['CONFIRMED', 'COMPLETED'],
  },
  {
    owner: 'mgomez',
    observations: 'Seed: keyboard, cancelled by the customer request',
    items: [{ sku: 'PROD-003', quantity: 2 }],
    transitions: ['CONFIRMED', 'CANCELLED'],
  },
];

const SEED_MARKER = 'Seed:';

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const log = (message) => console.log(`[orders-seed] ${message}`);

class SeedError extends Error {}

async function request(base, method, path, { token, body } = {}) {
  const headers = { Accept: 'application/json' };
  if (token) headers.Authorization = `Bearer ${token}`;
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  let response;
  try {
    response = await fetch(`${base}${path}`, {
      method,
      headers,
      body: body === undefined ? undefined : JSON.stringify(body),
      signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS),
    });
  } catch (error) {
    return { status: 0, body: undefined, error: `${error.cause?.code ?? error.name}` };
  }
  const text = await response.text();
  let json;
  try {
    json = text ? JSON.parse(text) : undefined;
  } catch {
    json = undefined;
  }
  return { status: response.status, body: json };
}

// Never include request bodies or tokens in messages: only method, path and status.
function describe(method, path, response) {
  return `${method} ${path} -> ${response.status || response.error}`;
}

async function waitFor(label, check, deadline) {
  let lastReason = 'not attempted';
  while (Date.now() < deadline) {
    const reason = await check();
    if (reason === true) return;
    lastReason = reason;
    await sleep(RETRY_DELAY_MS);
  }
  throw new SeedError(`${label} not ready before the deadline (${lastReason})`);
}

async function waitForHealth(deadline) {
  for (const path of ['/api/v1/health', '/api/v1/health/products', '/api/v1/health/orders']) {
    await waitFor(
      `gateway ${path}`,
      async () => {
        const response = await request(GATEWAY_URL, 'GET', path);
        return response.status === 200 ? true : describe('GET', path, response);
      },
      deadline,
    );
  }
  log('services are healthy');
}

// A 429 is never retried: hammering a throttled endpoint would extend the block.
async function login(username, deadline) {
  let result;
  await waitFor(
    `login ${username}`,
    async () => {
      const response = await request(AUTH_URL, 'POST', '/api/v1/auth/login', {
        body: { identifier: username, password: PASSWORD },
      });
      if (response.status === 429) {
        throw new SeedError(`login ${username} was throttled (429); wait one minute and run the seed again`);
      }
      if (response.status === 200 && response.body?.accessToken) {
        result = response.body.accessToken;
        return true;
      }
      if (response.status === 401) {
        throw new SeedError(`login ${username} rejected (401): was users-seed executed?`);
      }
      return describe('POST', '/api/v1/auth/login', response);
    },
    deadline,
  );
  return result;
}

// The operator sees every order, so one login is enough to know whether the seed ran.
// Seed orders carry the SEED_MARKER prefix in their observations.
async function seedOrdersExist(operatorToken) {
  for (let page = 0; ; page += 1) {
    const path = `/api/v1/orders?page=${page}&size=50`;
    const response = await request(GATEWAY_URL, 'GET', path, { token: operatorToken });
    if (response.status !== 200) {
      throw new SeedError(`could not list orders (${describe('GET', '/api/v1/orders', response)})`);
    }
    const content = response.body?.content ?? [];
    if (content.some((order) => String(order.observations ?? '').startsWith(SEED_MARKER))) return true;
    if (page + 1 >= (response.body?.totalPages ?? 0)) return false;
  }
}

async function loadCatalog(token, deadline) {
  let products;
  await waitFor(
    'product catalog',
    async () => {
      const response = await request(GATEWAY_URL, 'GET', '/api/v1/products/?page=1&limit=100', { token });
      if (response.status !== 200) return describe('GET', '/api/v1/products/', response);
      const list = Array.isArray(response.body) ? response.body : (response.body?.items ?? []);
      if (list.length === 0) return 'the catalog is empty (is PRODUCT_ENABLE_SEED true?)';
      products = list;
      return true;
    },
    deadline,
  );
  return new Map(products.map((product) => [product.sku, product]));
}

async function main() {
  if ((process.env.ORDERS_ENABLE_SEED ?? 'true').toLowerCase() === 'false') {
    log('ORDERS_ENABLE_SEED=false: skipped');
    return;
  }
  const deadline = Date.now() + READINESS_BUDGET_MS;
  await waitForHealth(deadline);

  const operatorToken = await login(OPERATOR, deadline);
  if (await seedOrdersExist(operatorToken)) {
    log('seed orders already exist: nothing to do');
    return;
  }

  const tokens = {};
  for (const username of CLIENTS) {
    tokens[username] = await login(username, deadline);
  }

  const catalog = await loadCatalog(tokens[CLIENTS[0]], deadline);
  const needed = new Map();
  for (const order of PLAN) {
    for (const item of order.items) {
      needed.set(item.sku, (needed.get(item.sku) ?? 0) + item.quantity);
    }
  }
  for (const [sku, quantity] of needed) {
    const product = catalog.get(sku);
    if (!product || product.estado === false) throw new SeedError(`product ${sku} is missing or inactive in the catalog`);
    if (product.stock < quantity) {
      throw new SeedError(`product ${sku} has stock ${product.stock}, the seed needs ${quantity}`);
    }
  }

  const created = [];
  for (const order of PLAN) {
    const response = await request(GATEWAY_URL, 'POST', '/api/v1/orders', {
      token: tokens[order.owner],
      body: {
        observations: order.observations,
        items: order.items.map((item) => ({ productId: catalog.get(item.sku).id, quantity: item.quantity })),
      },
    });
    if (response.status !== 201 || !response.body?.id) {
      throw new SeedError(`could not create an order for ${order.owner} (${describe('POST', '/api/v1/orders', response)})`);
    }
    created.push({ plan: order, id: response.body.id });
    log(`created order for ${order.owner} with ${order.items.length} item(s)`);
  }

  for (const { plan, id } of created) {
    for (const status of plan.transitions) {
      const path = `/api/v1/orders/${id}/status`;
      const response = await request(GATEWAY_URL, 'PATCH', path, { token: operatorToken, body: { status } });
      if (response.status !== 200) {
        throw new SeedError(`could not move an order of ${plan.owner} to ${status} (${describe('PATCH', '/api/v1/orders/{id}/status', response)})`);
      }
    }
    const final = plan.transitions.at(-1) ?? 'PENDING';
    log(`order of ${plan.owner} is ${final}`);
  }
  log(`seeded ${created.length} orders`);
}

main().catch((error) => {
  console.error(`[orders-seed] FAILED: ${error instanceof SeedError ? error.message : `unexpected error: ${error.message}`}`);
  process.exit(1);
});
