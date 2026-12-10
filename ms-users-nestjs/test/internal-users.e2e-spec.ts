import request from 'supertest';
import { type Harness, startHarness } from './support/harness.js';

const TOKEN = 'internal-service-token-with-at-least-32-chars';
const UNKNOWN = '22222222-2222-4222-8222-222222222222';

describe('Internal user lookup (e2e)', () => {
  let h: Harness;
  let client: { id: string; token: string };
  let operator: { id: string; token: string };
  let admin: { id: string; token: string };

  beforeAll(async () => {
    h = await startHarness({ USERS_SERVICE_TOKEN: TOKEN });
    client = await h.createUser('int-client', ['CLIENTE']);
    operator = await h.createUser('int-operator', ['OPERADOR']);
    admin = await h.createUser('int-admin', ['ADMIN']);
  });

  afterAll(async () => {
    await h?.stop();
  });

  const lookup = (id: string) => request(h.app.getHttpServer()).get(`/internal/v1/users/${id}`);

  it('returns 401 when the service token is missing', async () => {
    const response = await lookup(client.id).expect(401);
    expect(JSON.stringify(response.body)).not.toContain(client.id.slice(0, 8) + 'x');
  });

  it('returns 401 when the service token is wrong', async () => {
    await lookup(client.id).set('X-Service-Token', `${TOKEN}x`).expect(401);
    await lookup(client.id).set('X-Service-Token', 'short').expect(401);
  });

  it('does not accept a user bearer token on its own', async () => {
    await lookup(client.id).set('Authorization', `Bearer ${admin.token}`).expect(401);
  });

  it('does not accept a service token on the public api prefix', async () => {
    await request(h.app.getHttpServer())
      .get(`/api/v1/internal/v1/users/${client.id}`)
      .set('X-Service-Token', TOKEN)
      .expect(404);
  });

  it('returns 400 for an id that is not a uuid, once authenticated', async () => {
    await lookup('not-a-uuid').set('X-Service-Token', TOKEN).expect(400);
  });

  it('returns 404 for an unknown user', async () => {
    await lookup(UNKNOWN).set('X-Service-Token', TOKEN).expect(404);
  });

  it('returns the user with its active roles', async () => {
    const response = await lookup(client.id).set('X-Service-Token', TOKEN).expect(200);
    expect(response.body).toEqual({ userId: client.id, active: true, roles: ['CLIENTE'] });
    const op = await lookup(operator.id).set('X-Service-Token', TOKEN).expect(200);
    expect(op.body.roles).toEqual(['OPERADOR']);
  });

  it('omits inactive role assignments', async () => {
    const user = await h.createUser('int-mixed', ['CLIENTE', 'ADMIN']);
    await h.dataSource.query(`UPDATE user_roles SET estado = false WHERE user_id = $1 AND role_id = $2`, [
      user.id,
      h.roleIds.CLIENTE,
    ]);
    const response = await lookup(user.id).set('X-Service-Token', TOKEN).expect(200);
    expect(response.body.roles).toEqual(['ADMIN']);
  });

  it('reports a deactivated user as inactive', async () => {
    const user = await h.createUser('int-off', ['CLIENTE']);
    await h.dataSource.query(`UPDATE users SET estado = false WHERE id = $1`, [user.id]);
    const response = await lookup(user.id).set('X-Service-Token', TOKEN).expect(200);
    expect(response.body).toEqual({ userId: user.id, active: false, roles: ['CLIENTE'] });
  });

  it('returns 404 for a soft-deleted user', async () => {
    const user = await h.createUser('int-gone', ['CLIENTE']);
    await h.dataSource.query(`UPDATE users SET fecha_eliminacion = now() WHERE id = $1`, [user.id]);
    await lookup(user.id).set('X-Service-Token', TOKEN).expect(404);
  });
});
