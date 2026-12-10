import { type Harness, startHarness } from './support/harness.js';

describe('Migrations (e2e)', () => {
  let h: Harness;

  beforeAll(async () => {
    h = await startHarness();
  });

  afterAll(async () => {
    await h?.stop();
  });

  it('runs registered migrations on boot, after synchronize created the tables', async () => {
    const rows: { name: string }[] = await h.dataSource.query(`SELECT name FROM migrations ORDER BY id`);
    expect(rows.map(row => row.name)).toContain('VerifyBaseSchema1765324800000');
  });

  it('does not re-run migrations that were already applied', async () => {
    const before = await h.dataSource.query(`SELECT count(*)::int AS n FROM migrations`);
    const executed = await h.dataSource.runMigrations();
    expect(executed).toHaveLength(0);
    const after = await h.dataSource.query(`SELECT count(*)::int AS n FROM migrations`);
    expect(after).toEqual(before);
  });
});
