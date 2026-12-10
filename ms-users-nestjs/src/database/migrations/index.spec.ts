import { migrations } from './index.js';

describe('migrations registry', () => {
  it('registers migrations by class reference, never by glob path', () => {
    expect(migrations.length).toBeGreaterThan(0);
    for (const migration of migrations) expect(typeof migration).toBe('function');
  });

  it('uses unique names that end in a 13 digit timestamp', () => {
    const names = migrations.map(migration => migration.name);
    expect(new Set(names).size).toBe(names.length);
    for (const name of names) expect(name).toMatch(/\d{13}$/);
  });
});
