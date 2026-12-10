import request from 'supertest';
import { type Harness, startHarness } from './support/harness.js';

describe('Token introspection throttling with default configuration (e2e)', () => {
  let h: Harness;
  let token: string;

  beforeAll(async () => {
    delete process.env.AUTH_ME_RATE_LIMIT_MAX;
    h = await startHarness();
    token = (await h.createUser('throttle-user', ['CLIENTE'])).token;
  });

  afterAll(async () => {
    await h?.stop();
  });

  it('does not throttle more than 100 sequential /auth/me calls from the same IP', async () => {
    const statuses: number[] = [];
    for (let i = 0; i < 130; i++) {
      const response = await request(h.app.getHttpServer()).get('/api/v1/auth/me').set('Authorization', `Bearer ${token}`);
      statuses.push(response.status);
    }
    expect(statuses.filter(status => status !== 200)).toEqual([]);
  });

  it('keeps the 5 per minute limit on /auth/login', async () => {
    const statuses: number[] = [];
    for (let i = 0; i < 7; i++) {
      const response = await request(h.app.getHttpServer())
        .post('/api/v1/auth/login')
        .send({ identifier: 'nobody@example.com', password: 'wrong-password' });
      statuses.push(response.status);
    }
    expect(statuses).toEqual([401, 401, 401, 401, 401, 429, 429]);
  });
});
