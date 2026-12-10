import { ConflictException } from '@nestjs/common';
import { QueryFailedError } from 'typeorm';
import { UserRolesService } from './user-roles.service.js';
import { ROLE_EXCLUSIVITY_CONSTRAINT, isRoleExclusivityViolation } from './role-exclusivity.js';

function databaseRejection(): QueryFailedError {
  return new QueryFailedError('INSERT', [], {
    code: '23514',
    constraint: ROLE_EXCLUSIVITY_CONSTRAINT,
  } as unknown as Error);
}

function serviceWhoseTransactionFails(error: unknown): UserRolesService {
  const repository = { create: (value: unknown) => value, manager: { transaction: () => Promise.reject(error) } };
  const users = { exists: () => Promise.resolve(true) };
  const roles = { exists: () => Promise.resolve(true) };
  return new UserRolesService(repository as never, users as never, roles as never, {} as never);
}

describe('database exclusivity rejection', () => {
  it('is recognised only for the exclusivity constraint', () => {
    expect(isRoleExclusivityViolation(databaseRejection())).toBe(true);
    const other = new QueryFailedError('INSERT', [], { code: '23514', constraint: 'other' } as unknown as Error);
    expect(isRoleExclusivityViolation(other)).toBe(false);
    expect(isRoleExclusivityViolation(new Error('boom'))).toBe(false);
  });

  it('maps to 409 on create when a race slips past the service check', async () => {
    const service = serviceWhoseTransactionFails(databaseRejection());
    await expect(service.create({ userId: 'u', roleId: 'r' })).rejects.toBeInstanceOf(ConflictException);
  });

  it('maps to 409 on update when a race slips past the service check', async () => {
    const service = serviceWhoseTransactionFails(databaseRejection());
    await expect(service.update('u', 'r', { roleId: 'r', estado: true })).rejects.toBeInstanceOf(ConflictException);
  });

  it('keeps unrelated errors as they are', async () => {
    const service = serviceWhoseTransactionFails(new Error('boom'));
    await expect(service.create({ userId: 'u', roleId: 'r' })).rejects.toThrow('boom');
  });
});
