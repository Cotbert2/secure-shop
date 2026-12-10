import { type Harness, startHarness } from './support/harness.js';

async function sqlError(promise: Promise<unknown>): Promise<{ code?: string; constraint?: string } | null> {
  try {
    await promise;
    return null;
  } catch (error) {
    const driver = (error as { driverError?: { code?: string; constraint?: string } }).driverError;
    return driver ?? (error as { code?: string; constraint?: string });
  }
}

describe('Client and operator exclusivity (database trigger)', () => {
  let h: Harness;

  beforeAll(async () => {
    h = await startHarness();
  });

  afterAll(async () => {
    await h?.stop();
  });

  const insert = (userId: string, roleId: string, estado = true) =>
    h.dataSource.query(`INSERT INTO user_roles (user_id, role_id, estado, version) VALUES ($1, $2, $3, 1)`, [userId, roleId, estado]);

  it('exists after boot on a fresh database', async () => {
    const rows = await h.dataSource.query(
      `SELECT t.tgname FROM pg_trigger t WHERE t.tgrelid = 'user_roles'::regclass AND NOT t.tgisinternal`,
    );
    expect(rows.map((row: { tgname: string }) => row.tgname)).toContain('trg_user_roles_client_operator_exclusive');
  });

  it('rejects a raw INSERT that gives OPERADOR to a client', async () => {
    const { id } = await h.createUser('t-client', ['CLIENTE']);
    const error = await sqlError(insert(id, h.roleIds.OPERADOR));
    expect(error?.code).toBe('23514');
  });

  it('rejects a raw INSERT that gives CLIENTE to an operator', async () => {
    const { id } = await h.createUser('t-operator', ['OPERADOR']);
    const error = await sqlError(insert(id, h.roleIds.CLIENTE));
    expect(error?.code).toBe('23514');
  });

  it('accepts an inactive conflicting assignment and rejects its reactivation', async () => {
    const { id } = await h.createUser('t-inactive', ['CLIENTE']);
    await insert(id, h.roleIds.OPERADOR, false);
    const error = await sqlError(
      h.dataSource.query(`UPDATE user_roles SET estado = true WHERE user_id = $1 AND role_id = $2`, [id, h.roleIds.OPERADOR]),
    );
    expect(error?.code).toBe('23514');
  });

  it('rejects a raw UPDATE that rewrites an assignment into the opposite role', async () => {
    const { id } = await h.createUser('t-rewrite', ['CLIENTE', 'ADMIN']);
    const error = await sqlError(
      h.dataSource.query(`UPDATE user_roles SET role_id = $2 WHERE user_id = $1 AND role_id = $3`, [
        id,
        h.roleIds.OPERADOR,
        h.roleIds.ADMIN,
      ]),
    );
    expect(error?.code).toBe('23514');
  });

  it('allows unrelated combinations and updates', async () => {
    const { id } = await h.createUser('t-ok', ['CLIENTE']);
    await insert(id, h.roleIds.ADMIN);
    await h.dataSource.query(`UPDATE user_roles SET estado = false WHERE user_id = $1 AND role_id = $2`, [id, h.roleIds.CLIENTE]);
    await insert(id, h.roleIds.OPERADOR);
  });

  it('serializes concurrent inserts so only one of CLIENTE and OPERADOR wins', async () => {
    const { id } = await h.createUser('t-race', ['ADMIN']);
    const attempt = async (roleId: string) => {
      const runner = h.dataSource.createQueryRunner();
      await runner.connect();
      await runner.startTransaction();
      try {
        await runner.query(`INSERT INTO user_roles (user_id, role_id, estado, version) VALUES ($1, $2, true, 1)`, [id, roleId]);
        await new Promise(resolve => setTimeout(resolve, 300));
        await runner.commitTransaction();
        return 'ok';
      } catch (error) {
        await runner.rollbackTransaction();
        return (error as { code?: string }).code ?? 'error';
      } finally {
        await runner.release();
      }
    };
    const results = await Promise.all([attempt(h.roleIds.CLIENTE), attempt(h.roleIds.OPERADOR)]);
    expect([...results].sort()).toEqual(['23514', 'ok']);
  });
});
