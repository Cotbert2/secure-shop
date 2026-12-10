import { NestFactory } from '@nestjs/core';
import { JwtService } from '@nestjs/jwt';
import { NestExpressApplication } from '@nestjs/platform-express';
import {
  PostgreSqlContainer,
  StartedPostgreSqlContainer,
} from '@testcontainers/postgresql';
import type { DataSource } from 'typeorm';

export type RoleName = 'ADMIN' | 'CLIENTE' | 'OPERADOR';

export interface Harness {
  app: NestExpressApplication;
  dataSource: DataSource;
  postgres: StartedPostgreSqlContainer;
  /** Ids of the three base roles, keyed by name. */
  roleIds: Record<RoleName, string>;
  /** Creates an active user holding the given active roles and returns a bearer token for it. */
  createUser(username: string, roles: RoleName[]): Promise<{ id: string; token: string }>;
  /** Mints a valid access token for an existing user without going through the throttled login. */
  tokenFor(userId: string, username: string): string;
  stop(): Promise<void>;
}

let sequence = 0;

/**
 * Boots the real application against a throwaway Postgres container. Env
 * overrides are applied before AppModule is imported because ConfigModule
 * validates process.env at import time.
 */
export async function startHarness(env: Record<string, string> = {}): Promise<Harness> {
  const postgres = await new PostgreSqlContainer('postgres:16-alpine')
    .withDatabase('user_db')
    .withUsername('user_app')
    .withPassword('E2e_Password_2026.Throwaway')
    .start();

  Object.assign(process.env, {
    NODE_ENV: 'test',
    CORS_ORIGINS: 'http://localhost:3000',
    DB_HOST: postgres.getHost(),
    DB_PORT: String(postgres.getPort()),
    DB_USERNAME: postgres.getUsername(),
    DB_PASSWORD: postgres.getPassword(),
    DB_DATABASE: postgres.getDatabase(),
    DB_SSL: 'false',
    JWT_SECRET: 'e2e-jwt-secret-that-is-at-least-32-characters-long',
    ...env,
  });

  const { AppModule } = await import('../../src/app.module.js');
  const { configureHttpApp } = await import('../../src/http-app.config.js');
  const { DataSource: DataSourceClass } = await import('typeorm');
  const { User } = await import('../../src/users/entities/user.entity.js');
  const { Role } = await import('../../src/roles/entities/role.entity.js');
  const { UserRole } = await import('../../src/user-roles/entities/user-role.entity.js');

  const app = await NestFactory.create<NestExpressApplication>(AppModule, { logger: false });
  configureHttpApp(app);
  await app.init();

  const dataSource = app.get(DataSourceClass);
  const jwt = app.get(JwtService);

  const roleIds = {} as Record<RoleName, string>;
  for (const rol of ['ADMIN', 'CLIENTE', 'OPERADOR'] as const) {
    const role = await dataSource.getRepository(Role).save({ rol, estado: true });
    roleIds[rol] = role.id;
  }

  const tokenFor = (userId: string, username: string) =>
    jwt.sign({ sub: userId, username, tokenVersion: 0, typ: 'access' });

  return {
    app,
    dataSource,
    postgres,
    roleIds,
    tokenFor,
    async createUser(username, roles) {
      const n = ++sequence;
      const user = await dataSource.getRepository(User).save({
        cedula: String(1000000000 + n),
        nombres: 'Test',
        apellidos: 'User',
        fechaNacimiento: '1990-01-01',
        username,
        email: `${username}@example.com`,
        telefono: String(2000000000 + n),
        passwordHash: 'not-a-real-hash',
        estado: true,
      });
      for (const rol of roles) {
        await dataSource.getRepository(UserRole).save({ userId: user.id, roleId: roleIds[rol], estado: true });
      }
      return { id: user.id, token: tokenFor(user.id, username) };
    },
    async stop() {
      await app.close();
      await postgres.stop();
    },
  };
}
