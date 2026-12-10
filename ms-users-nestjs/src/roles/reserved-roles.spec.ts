import { QueryFailedError } from 'typeorm';
import { ConflictException } from '@nestjs/common';
import { RolesService } from './roles.service.js';
import { RESERVED_ROLE_CONSTRAINT, isReservedRoleName, isReservedRoleViolation } from './reserved-roles.js';

describe('isReservedRoleName', () => {
  it.each(['ADMIN', 'CLIENTE', 'OPERADOR', 'cliente', ' Operador ', 'admin\n'])('flags %j', name => {
    expect(isReservedRoleName(name)).toBe(true);
  });

  it.each(['SUPERVISOR', 'CLIENTE2', 'ADMINISTRADOR', ''])('accepts %j', name => {
    expect(isReservedRoleName(name)).toBe(false);
  });
});

describe('database rejection mapping', () => {
  const rejection = () =>
    new QueryFailedError('UPDATE', [], { code: '23514', constraint: RESERVED_ROLE_CONSTRAINT } as unknown as Error);

  it('is recognised only for the reserved role constraint', () => {
    expect(isReservedRoleViolation(rejection())).toBe(true);
    const other = new QueryFailedError('UPDATE', [], { code: '23514', constraint: 'other' } as unknown as Error);
    expect(isReservedRoleViolation(other)).toBe(false);
  });

  it('maps to 409 on update when a rename slips past the service check', async () => {
    const repository = {
      update: () => Promise.reject(rejection()),
      findOneBy: () => Promise.resolve({ id: 'r', rol: 'SUPERVISOR' }),
    };
    const service = new RolesService(repository as never);
    await expect(service.update('r', { rol: 'OTHER' })).rejects.toBeInstanceOf(ConflictException);
  });
});
