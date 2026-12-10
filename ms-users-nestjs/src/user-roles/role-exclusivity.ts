import { QueryFailedError } from 'typeorm';

/**
 * Roles that can never be active on the same user at the same time. The same
 * rule is enforced in the database by a trigger on user_roles.
 */
export const CLIENT_ROLE = 'CLIENTE';
export const OPERATOR_ROLE = 'OPERADOR';

export const ROLE_EXCLUSIVITY_MESSAGE =
  'Un usuario no puede tener los roles CLIENTE y OPERADOR al mismo tiempo';

export function violatesRoleExclusivity(roleNames: Iterable<string>): boolean {
  const names = new Set([...roleNames].map(name => name.toUpperCase()));
  return names.has(CLIENT_ROLE) && names.has(OPERATOR_ROLE);
}

/** Name of the constraint reported by the user_roles exclusivity trigger. */
export const ROLE_EXCLUSIVITY_CONSTRAINT = 'user_roles_client_operator_exclusive';

/**
 * True when the database trigger rejected a write because it would leave the
 * user with active CLIENTE and OPERADOR assignments (SQLSTATE 23514).
 */
export function isRoleExclusivityViolation(error: unknown): boolean {
  if (!(error instanceof QueryFailedError)) return false;
  const driver = error.driverError as { code?: string; constraint?: string } | undefined;
  return driver?.code === '23514' && driver.constraint === ROLE_EXCLUSIVITY_CONSTRAINT;
}
