import request from 'supertest';
import { type Harness, startHarness } from './support/harness.js';

describe('Login throttle without TRUST_PROXY (e2e)', () => {
  let h: Harness;

  beforeAll(async () => {
    delete process.env.TRUST_PROXY;
    h = await startHarness();
  });

  afterAll(async () => {
    await h?.stop();
  });

  it('cannot be escaped by sending a different X-Forwarded-For on every attempt', async () => {
    const statuses: number[] = [];
    for (let i = 0; i < 7; i++) {
      const response = await request(h.app.getHttpServer())
        .post('/api/v1/auth/login')
        .set('X-Forwarded-For', `203.0.113.${i}`)
        .send({ identifier: 'nobody@example.com', password: 'wrong-password' });
      statuses.push(response.status);
    }
    expect(statuses).toEqual([401, 401, 401, 401, 401, 429, 429]);
  });
});
