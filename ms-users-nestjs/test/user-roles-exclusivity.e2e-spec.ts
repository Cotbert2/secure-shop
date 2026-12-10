import request from 'supertest';
import { type Harness, startHarness } from './support/harness.js';

describe('Client and operator exclusivity (API)', () => {
  let h: Harness;
  let admin: { id: string; token: string };

  beforeAll(async () => {
    h = await startHarness();
    admin = await h.createUser('admin1', ['ADMIN']);
  });

  afterAll(async () => {
    await h?.stop();
  });

  const grant = (token: string, userId: string, roleId: string) =>
    request(h.app.getHttpServer())
      .post('/api/v1/user-roles')
      .set('Authorization', `Bearer ${token}`)
      .send({ userId, roleId });

  it('rejects granting OPERADOR to a client with 409', async () => {
    const client = await h.createUser('client1', ['CLIENTE']);
    await grant(admin.token, client.id, h.roleIds.OPERADOR).expect(409);
  });

  it('rejects granting CLIENTE to an operator with 409', async () => {
    const operator = await h.createUser('operator1', ['OPERADOR']);
    await grant(admin.token, operator.id, h.roleIds.CLIENTE).expect(409);
  });

  it('allows granting OPERADOR when the client assignment is inactive', async () => {
    const user = await h.createUser('formerclient', ['CLIENTE']);
    await h.dataSource.query(`UPDATE user_roles SET estado = false WHERE user_id = $1`, [user.id]);
    await grant(admin.token, user.id, h.roleIds.OPERADOR).expect(201);
  });

  it('allows granting ADMIN to a client', async () => {
    const client = await h.createUser('client2', ['CLIENTE']);
    await grant(admin.token, client.id, h.roleIds.ADMIN).expect(201);
  });

  it('rejects reactivating a CLIENTE assignment for an active operator with 409', async () => {
    const user = await h.createUser('flip1', ['CLIENTE']);
    await h.dataSource.query(`UPDATE user_roles SET estado = false WHERE user_id = $1`, [user.id]);
    await grant(admin.token, user.id, h.roleIds.OPERADOR).expect(201);
    await request(h.app.getHttpServer())
      .patch(`/api/v1/user-roles/${user.id}/${h.roleIds.CLIENTE}`)
      .set('Authorization', `Bearer ${admin.token}`)
      .send({ roleId: h.roleIds.CLIENTE, estado: true })
      .expect(409);
  });

  it('rejects switching an assignment to the opposite role with 409', async () => {
    const user = await h.createUser('switch1', ['CLIENTE', 'ADMIN']);
    await request(h.app.getHttpServer())
      .patch(`/api/v1/user-roles/${user.id}/${h.roleIds.ADMIN}`)
      .set('Authorization', `Bearer ${admin.token}`)
      .send({ roleId: h.roleIds.OPERADOR, estado: true })
      .expect(409);
  });

  it('allows deactivating an assignment', async () => {
    const user = await h.createUser('deact1', ['CLIENTE']);
    await request(h.app.getHttpServer())
      .patch(`/api/v1/user-roles/${user.id}/${h.roleIds.CLIENTE}`)
      .set('Authorization', `Bearer ${admin.token}`)
      .send({ roleId: h.roleIds.CLIENTE, estado: false })
      .expect(204);
  });

  it('lets an admin create a user with a single OPERADOR role', async () => {
    const response = await request(h.app.getHttpServer())
      .post('/api/v1/users')
      .set('Authorization', `Bearer ${admin.token}`)
      .send({
        cedula: '1712345675',
        nombres: 'Ana',
        apellidos: 'Lopez',
        fechaNacimiento: '1990-01-01',
        email: 'ana.lopez@example.com',
        telefono: '0991234567',
        roleId: h.roleIds.OPERADOR,
      });
    expect(response.status).toBe(201);
    const roles = await h.dataSource.query(
      `SELECT r.rol FROM user_roles ur JOIN roles r ON r.id = ur.role_id WHERE ur.user_id = $1`,
      [response.body.id],
    );
    expect(roles).toEqual([{ rol: 'OPERADOR' }]);
  });
});
