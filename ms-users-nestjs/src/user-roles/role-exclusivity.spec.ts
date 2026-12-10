import { violatesRoleExclusivity } from './role-exclusivity.js';

describe('violatesRoleExclusivity', () => {
  it('flags CLIENTE together with OPERADOR', () => {
    expect(violatesRoleExclusivity(['CLIENTE', 'OPERADOR'])).toBe(true);
    expect(violatesRoleExclusivity(['OPERADOR', 'ADMIN', 'CLIENTE'])).toBe(true);
  });

  it('is case insensitive', () => {
    expect(violatesRoleExclusivity(['cliente', 'Operador'])).toBe(true);
  });

  it.each([[[]], [['CLIENTE']], [['OPERADOR']], [['ADMIN', 'CLIENTE']], [['ADMIN', 'OPERADOR']], [['CLIENTE', 'CLIENTE']]])(
    'accepts %j',
    (roles: string[]) => {
      expect(violatesRoleExclusivity(roles)).toBe(false);
    },
  );
});
