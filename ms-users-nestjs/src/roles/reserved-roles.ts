import { QueryFailedError } from 'typeorm';

/**
 * System role names. Authorization and the client/operator exclusivity rule
 * depend on them, so they can be neither renamed nor taken by another role.
 * The same rule is enforced in the database by a trigger on roles.
 */
export const RESERVED_ROLE_NAMES = ['ADMIN', 'CLIENTE', 'OPERADOR'] as const;

export const RESERVED_ROLE_MESSAGE = 'Los nombres de los roles del sistema (ADMIN, CLIENTE, OPERADOR) no se pueden usar para renombrar';

/** Name of the constraint reported by the roles trigger. */
export const RESERVED_ROLE_CONSTRAINT = 'roles_system_names_immutable';

export function isReservedRoleName(name: string): boolean {
  return (RESERVED_ROLE_NAMES as readonly string[]).includes(name.trim().toUpperCase());
}

export function isReservedRoleViolation(error: unknown): boolean {
  if (!(error instanceof QueryFailedError)) return false;
  const driver = error.driverError as { code?: string; constraint?: string } | undefined;
  return driver?.code === '23514' && driver.constraint === RESERVED_ROLE_CONSTRAINT;
}
