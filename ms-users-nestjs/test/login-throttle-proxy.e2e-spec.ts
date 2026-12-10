import request from 'supertest';
import { type Harness, startHarness } from './support/harness.js';

const WRONG_LOGIN = { identifier: 'nobody@example.com', password: 'wrong-password' };

// One harness per file: ConfigModule validates process.env when AppModule is
// first imported, so a second configuration needs its own spec file (see
// login-throttle-untrusted.e2e-spec.ts for the TRUST_PROXY-unset case).
describe('Login throttle behind one trusted proxy hop, TRUST_PROXY=1 (e2e)', () => {
  let h: Harness;

  beforeAll(async () => {
    h = await startHarness({ TRUST_PROXY: '1' });
  });

  afterAll(async () => {
    await h?.stop();
  });

  const login = (forwardedFor: string) =>
    request(h.app.getHttpServer())
      .post('/api/v1/auth/login')
      .set('X-Forwarded-For', forwardedFor)
      .send(WRONG_LOGIN);

  it('gives each client address its own login budget', async () => {
    const clientA: number[] = [];
    for (let i = 0; i < 6; i++) clientA.push((await login('203.0.113.10')).status);
    expect(clientA).toEqual([401, 401, 401, 401, 401, 429]);

    // Client A is blocked, client B has not spent anything.
    expect((await login('203.0.113.11')).status).toBe(401);
  });

  it('keys on the address the proxy appended, not on one the client prepended', async () => {
    // The proxy appends the real peer last; anything before it is client-supplied.
    const statuses: number[] = [];
    for (let i = 0; i < 6; i++) statuses.push((await login(`198.51.100.${i}, 203.0.113.20`)).status);
    expect(statuses).toEqual([401, 401, 401, 401, 401, 429]);
  });
});
