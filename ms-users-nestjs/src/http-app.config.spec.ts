import { Body, Controller, Get, Module, Post } from '@nestjs/common';
import { ConfigModule } from '@nestjs/config';
import { NestFactory } from '@nestjs/core';
import { NestExpressApplication } from '@nestjs/platform-express';
import { IsString } from 'class-validator';
import request from 'supertest';
import { configureHttpApp } from './http-app.config.js';

class EchoDto {
  @IsString()
  name!: string;
}

@Controller('probe')
class ProbeController {
  @Get()
  read() {
    return { ok: true };
  }

  @Post()
  write(@Body() dto: EchoDto) {
    return dto;
  }
}

@Module({
  imports: [
    ConfigModule.forRoot({
      isGlobal: true,
      ignoreEnvFile: true,
      load: [() => ({ NODE_ENV: 'test', CORS_ORIGINS: 'http://allowed.test' })],
    }),
  ],
  controllers: [ProbeController],
})
class ProbeModule {}

describe('configureHttpApp', () => {
  let app: NestExpressApplication;

  beforeAll(async () => {
    app = await NestFactory.create<NestExpressApplication>(ProbeModule, {
      logger: false,
    });
    configureHttpApp(app);
    await app.init();
  });

  afterAll(async () => {
    await app.close();
  });

  it('serves routes under the /api/v1 prefix', async () => {
    await request(app.getHttpServer()).get('/api/v1/probe').expect(200);
    await request(app.getHttpServer()).get('/probe').expect(404);
  });

  it('rejects properties that are not declared in the dto', async () => {
    await request(app.getHttpServer())
      .post('/api/v1/probe')
      .send({ name: 'a', extra: 'b' })
      .expect(400);
  });

  it('restricts CORS to the configured origins', async () => {
    const allowed = await request(app.getHttpServer())
      .get('/api/v1/probe')
      .set('Origin', 'http://allowed.test');
    const denied = await request(app.getHttpServer())
      .get('/api/v1/probe')
      .set('Origin', 'http://evil.test');

    expect(allowed.headers['access-control-allow-origin']).toBe(
      'http://allowed.test',
    );
    expect(denied.headers['access-control-allow-origin']).toBeUndefined();
  });
});
