import type { MigrationInterface, QueryRunner } from 'typeorm';

/**
 * Database-level guarantee that system role names (ADMIN, CLIENTE, OPERADOR)
 * are never renamed and never taken by another role through a rename.
 */
export class RolesSystemNamesTrigger1765497600000 implements MigrationInterface {
  name = 'RolesSystemNamesTrigger1765497600000';

  async up(queryRunner: QueryRunner): Promise<void> {
    await queryRunner.query(`
      CREATE OR REPLACE FUNCTION roles_system_names_immutable() RETURNS trigger
      LANGUAGE plpgsql AS $fn$
      BEGIN
        IF upper(btrim(OLD.rol)) IN ('ADMIN', 'CLIENTE', 'OPERADOR')
           OR upper(btrim(NEW.rol)) IN ('ADMIN', 'CLIENTE', 'OPERADOR') THEN
          RAISE EXCEPTION 'System role names cannot be renamed or reused'
            USING ERRCODE = 'check_violation', CONSTRAINT = 'roles_system_names_immutable';
        END IF;
        RETURN NEW;
      END;
      $fn$
    `);
    await queryRunner.query(`
      CREATE TRIGGER trg_roles_system_names_immutable
      BEFORE UPDATE ON roles
      FOR EACH ROW
      WHEN (OLD.rol IS DISTINCT FROM NEW.rol)
      EXECUTE FUNCTION roles_system_names_immutable()
    `);
  }

  async down(queryRunner: QueryRunner): Promise<void> {
    await queryRunner.query(`DROP TRIGGER IF EXISTS trg_roles_system_names_immutable ON roles`);
    await queryRunner.query(`DROP FUNCTION IF EXISTS roles_system_names_immutable()`);
  }
}
