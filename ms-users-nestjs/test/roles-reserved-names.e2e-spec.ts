import request from 'supertest';
import { type Harness, startHarness } from './support/harness.js';

async function sqlCode(promise: Promise<unknown>): Promise<string | null> {
  try {
    await promise;
    return null;
  } catch (error) {
    const driver = (error as { driverError?: { code?: string } }).driverError;
    return driver?.code ?? (error as { code?: string }).code ?? 'error';
  }
}

describe('Reserved system role names', () => {
  let h: Harness;
  let admin: { id: string; token: string };
  let customId: string;

  beforeAll(async () => {
    h = await startHarness();
    admin = await h.createUser('roles-admin', ['ADMIN']);
    const rows = await h.dataSource.query(
      `INSERT INTO roles (rol, estado, version) VALUES ('SUPERVISOR', true, 1) RETURNING id`,
    );
    customId = rows[0].id;
  });

  afterAll(async () => {
    await h?.stop();
  });

  const rename = (id: string, rol: string) =>
    request(h.app.getHttpServer()).patch(`/api/v1/roles/${id}`).set('Authorization', `Bearer ${admin.token}`).send({ rol });

  describe('API', () => {
    it.each(['CLIENTE', 'cliente', ' Cliente ', 'OPERADOR', 'operador', 'ADMIN', 'admin '])(
      'rejects renaming a custom role to %j with 409',
      async name => {
        await rename(customId, name).expect(409);
      },
    );

    it.each(['ADMIN', 'CLIENTE', 'OPERADOR'] as const)('rejects renaming the %s role with 409', async name => {
      await rename(h.roleIds[name], 'RENAMED_ROLE').expect(409);
    });

    it('rejects creating a role whose normalized name is reserved with 409', async () => {
      for (const name of ['cliente', ' operador ', 'Admin']) {
        await request(h.app.getHttpServer())
          .post('/api/v1/roles')
          .set('Authorization', `Bearer ${admin.token}`)
          .send({ rol: name })
          .expect(409);
      }
    });

    it('still allows renaming a custom role to another custom name', async () => {
      const response = await rename(customId, 'SUPERVISOR_2').expect(200);
      expect(response.body.rol).toBe('SUPERVISOR_2');
    });

    it('still allows updating a system role without changing its name', async () => {
      await request(h.app.getHttpServer())
        .patch(`/api/v1/roles/${h.roleIds.CLIENTE}`)
        .set('Authorization', `Bearer ${admin.token}`)
        .send({ rol: 'CLIENTE', estado: true })
        .expect(200);
    });
  });

  describe('database trigger', () => {
    it('exists after boot', async () => {
      const rows = await h.dataSource.query(
        `SELECT tgname FROM pg_trigger WHERE tgrelid = 'roles'::regclass AND NOT tgisinternal`,
      );
      expect(rows.map((row: { tgname: string }) => row.tgname)).toContain('trg_roles_system_names_immutable');
    });

    it.each(['ADMIN', 'CLIENTE', 'OPERADOR'] as const)('rejects a raw rename of the %s role', async name => {
      const code = await sqlCode(h.dataSource.query(`UPDATE roles SET rol = 'OTHER_NAME' WHERE id = $1`, [h.roleIds[name]]));
      expect(code).toBe('23514');
    });

    it.each(['CLIENTE', 'cliente', ' Operador ', 'admin'])('rejects a raw rename of a custom role to %j', async name => {
      const code = await sqlCode(h.dataSource.query(`UPDATE roles SET rol = $2 WHERE id = $1`, [customId, name]));
      expect(code).toBe('23514');
    });

    it('allows a raw rename between non-system names and updates that keep the name', async () => {
      await h.dataSource.query(`UPDATE roles SET rol = 'AUDITOR' WHERE id = $1`, [customId]);
      await h.dataSource.query(`UPDATE roles SET estado = true WHERE id = $1`, [h.roleIds.CLIENTE]);
    });
  });
});
