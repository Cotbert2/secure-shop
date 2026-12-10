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
