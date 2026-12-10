import request from 'supertest';
import { type Harness, startHarness } from './support/harness.js';

describe('Token introspection dedicated limit (e2e)', () => {
  let h: Harness;
  let token: string;

  beforeAll(async () => {
    h = await startHarness({ AUTH_ME_RATE_LIMIT_MAX: '5' });
    token = (await h.createUser('limit-user', ['CLIENTE'])).token;
  });

  afterAll(async () => {
    await h?.stop();
  });

  it('throttles /auth/me once the configured limit is exceeded', async () => {
    const statuses: number[] = [];
    for (let i = 0; i < 7; i++) {
      const response = await request(h.app.getHttpServer()).get('/api/v1/auth/me').set('Authorization', `Bearer ${token}`);
      statuses.push(response.status);
    }
    expect(statuses).toEqual([200, 200, 200, 200, 200, 429, 429]);
  });

  it('does not let /auth/me consume the budget of other endpoints', async () => {
    const response = await request(h.app.getHttpServer()).get('/api/v1/users/me').set('Authorization', `Bearer ${token}`);
    expect(response.status).toBe(200);
  });
});
