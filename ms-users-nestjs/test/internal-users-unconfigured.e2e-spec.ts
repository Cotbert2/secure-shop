import request from 'supertest';
import { type Harness, startHarness } from './support/harness.js';

describe('Internal user lookup without a configured token (e2e)', () => {
  let h: Harness;
  let client: { id: string; token: string };

  beforeAll(async () => {
    delete process.env.USERS_SERVICE_TOKEN;
    h = await startHarness();
    client = await h.createUser('unconf-client', ['CLIENTE']);
  });

  afterAll(async () => {
    await h?.stop();
  });

  it('rejects every request with 401, whatever token is sent', async () => {
    const url = `/internal/v1/users/${client.id}`;
    await request(h.app.getHttpServer()).get(url).expect(401);
    await request(h.app.getHttpServer()).get(url).set('X-Service-Token', '').expect(401);
    await request(h.app.getHttpServer()).get(url).set('X-Service-Token', 'undefined').expect(401);
    await request(h.app.getHttpServer()).get(url).set('X-Service-Token', 'x'.repeat(40)).expect(401);
  });
});
