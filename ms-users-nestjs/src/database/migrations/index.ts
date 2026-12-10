import type { MigrationInterface } from 'typeorm';
import { VerifyBaseSchema1765324800000 } from './1765324800000-verify-base-schema.js';
import { UserRolesExclusivityTrigger1765411200000 } from './1765411200000-user-roles-exclusivity-trigger.js';
import { RolesSystemNamesTrigger1765497600000 } from './1765497600000-roles-system-names-trigger.js';

/**
 * Migrations are registered by class reference, not by glob path, so they
 * resolve identically under vitest (ts sources) and in the compiled dist/.
 */
export const migrations: (new () => MigrationInterface)[] = [
  VerifyBaseSchema1765324800000,
  UserRolesExclusivityTrigger1765411200000,
  RolesSystemNamesTrigger1765497600000,
];
