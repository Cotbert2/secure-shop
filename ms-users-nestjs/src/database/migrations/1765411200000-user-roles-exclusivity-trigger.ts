import type { MigrationInterface, QueryRunner } from 'typeorm';

/**
 * Database-level guarantee that a user never holds active CLIENTE and
 * OPERADOR assignments at the same time, even if the API check is bypassed.
 */
export class UserRolesExclusivityTrigger1765411200000 implements MigrationInterface {
  name = 'UserRolesExclusivityTrigger1765411200000';

  async up(queryRunner: QueryRunner): Promise<void> {
    await queryRunner.query(`
      CREATE OR REPLACE FUNCTION user_roles_client_operator_exclusive() RETURNS trigger
      LANGUAGE plpgsql AS $fn$
      DECLARE
        own_role text;
        replaced_role uuid;
        conflicting boolean;
      BEGIN
        IF NEW.estado IS NOT TRUE THEN
          RETURN NEW;
        END IF;

        SELECT upper(rol) INTO own_role FROM roles WHERE id = NEW.role_id;
        IF own_role IS NULL OR own_role NOT IN ('CLIENTE', 'OPERADOR') THEN
          RETURN NEW;
        END IF;

        -- Serialize concurrent writers of the same user so each one sees the
        -- other's committed assignment.
        PERFORM pg_advisory_xact_lock(hashtextextended('user_roles:' || NEW.user_id::text, 0));

        replaced_role := CASE WHEN TG_OP = 'UPDATE' THEN OLD.role_id ELSE NEW.role_id END;

        SELECT EXISTS (
          SELECT 1
          FROM user_roles ur
          JOIN roles r ON r.id = ur.role_id
          WHERE ur.user_id = NEW.user_id
            AND ur.estado = TRUE
            AND ur.role_id <> NEW.role_id
            AND ur.role_id <> replaced_role
            AND upper(r.rol) = CASE own_role WHEN 'CLIENTE' THEN 'OPERADOR' ELSE 'CLIENTE' END
        ) INTO conflicting;

        IF conflicting THEN
          RAISE EXCEPTION 'A user cannot hold CLIENTE and OPERADOR at the same time'
            USING ERRCODE = 'check_violation', CONSTRAINT = 'user_roles_client_operator_exclusive';
        END IF;

        RETURN NEW;
      END;
      $fn$
    `);
    await queryRunner.query(`
      CREATE TRIGGER trg_user_roles_client_operator_exclusive
      BEFORE INSERT OR UPDATE ON user_roles
      FOR EACH ROW EXECUTE FUNCTION user_roles_client_operator_exclusive()
    `);
  }

  async down(queryRunner: QueryRunner): Promise<void> {
    await queryRunner.query(`DROP TRIGGER IF EXISTS trg_user_roles_client_operator_exclusive ON user_roles`);
    await queryRunner.query(`DROP FUNCTION IF EXISTS user_roles_client_operator_exclusive()`);
  }
}
