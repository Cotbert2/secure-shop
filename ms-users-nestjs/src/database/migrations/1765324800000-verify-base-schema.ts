import type { MigrationInterface, QueryRunner } from 'typeorm';

/**
 * Baseline migration. It fails if the tables that later migrations build on
 * are missing, which proves migrations run after schema synchronization.
 */
export class VerifyBaseSchema1765324800000 implements MigrationInterface {
  name = 'VerifyBaseSchema1765324800000';

  async up(queryRunner: QueryRunner): Promise<void> {
    for (const table of ['users', 'roles', 'user_roles']) {
      const [{ exists }] = (await queryRunner.query(
        `SELECT to_regclass($1) IS NOT NULL AS exists`,
        [`public.${table}`],
      )) as { exists: boolean }[];
      if (!exists) throw new Error(`Table ${table} must exist before migrations run`);
    }
  }

  async down(): Promise<void> {
    // Nothing to revert: the migration only verifies the schema.
  }
}
