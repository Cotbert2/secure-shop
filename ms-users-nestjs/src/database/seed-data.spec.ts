import { rolesSeed, usersSeed } from './seed-data.js';

describe('seed data', () => {
  it('never gives a seed user both CLIENTE and OPERADOR', () => {
    for (const user of usersSeed) {
      const roles: readonly string[] = user.roles;
      expect(
        roles.includes('CLIENTE') && roles.includes('OPERADOR'),
        `${user.username} holds CLIENTE and OPERADOR`,
      ).toBe(false);
    }
  });

  it('only references declared roles', () => {
    const declared: readonly string[] = rolesSeed;
    for (const user of usersSeed) {
      for (const role of user.roles) expect(declared).toContain(role);
    }
  });

  it('keeps cvega as client only and amendoza as operator only', () => {
    const byName = new Map(usersSeed.map((user) => [user.username, user.roles]));
    expect(byName.get('cvega')).toEqual(['CLIENTE']);
    expect(byName.get('amendoza')).toEqual(['OPERADOR']);
  });
});
