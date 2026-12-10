import { NestFactory } from '@nestjs/core';
import { NestExpressApplication } from '@nestjs/platform-express';
import {
  PostgreSqlContainer,
  StartedPostgreSqlContainer,
} from '@testcontainers/postgresql';
import request from 'supertest';

describe('Users service (e2e)', () => {
  let postgres: StartedPostgreSqlContainer;
  let app: NestExpressApplication;

  beforeAll(async () => {
    postgres = await new PostgreSqlContainer('postgres:16-alpine')
      .withDatabase('user_db')
      .withUsername('user_app')
      .withPassword('E2e_Password_2026.Throwaway')
      .start();

    // The env must be in place before AppModule is imported, because
    // ConfigModule.forRoot validates process.env when the module is loaded.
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
    });

    const { AppModule } = await import('../src/app.module.js');
    const { configureHttpApp } = await import('../src/http-app.config.js');

    app = await NestFactory.create<NestExpressApplication>(AppModule, {
      logger: false,
    });
    configureHttpApp(app);
    await app.init();
  });

  afterAll(async () => {
    await app?.close();
    await postgres?.stop();
  });

  it('GET /api/v1/health returns 200', async () => {
    const response = await request(app.getHttpServer())
      .get('/api/v1/health')
      .expect(200);

    expect(response.body.status).toBe('ok');
    expect(response.body.service).toBe('user-service');
  });

  it('POST /api/v1/auth/login with wrong credentials returns 401', async () => {
    await request(app.getHttpServer())
      .post('/api/v1/auth/login')
      .send({ identifier: 'nobody@example.com', password: 'wrong-password' })
      .expect(401);
  });
});
