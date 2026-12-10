import type { MigrationInterface } from 'typeorm';
import { VerifyBaseSchema1765324800000 } from './1765324800000-verify-base-schema.js';

/**
 * Migrations are registered by class reference, not by glob path, so they
 * resolve identically under vitest (ts sources) and in the compiled dist/.
 */
export const migrations: (new () => MigrationInterface)[] = [VerifyBaseSchema1765324800000];
