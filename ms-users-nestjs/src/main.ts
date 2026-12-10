import { ConfigService } from '@nestjs/config';
import { NestFactory } from '@nestjs/core';
import { NestExpressApplication } from '@nestjs/platform-express';
import { AppModule } from './app.module.js';
import { configureHttpApp } from './http-app.config.js';

async function bootstrap() {
  const app = await NestFactory.create<NestExpressApplication>(AppModule);
  const config = app.get(ConfigService);
  const nodeEnv = config.get<string>('NODE_ENV');

  configureHttpApp(app);

  app.enableShutdownHooks();
  const port = config.get<number>('PORT') ?? 3001;
  await app.listen(port);
  console.log(`User Service: http://localhost:${port}/api/v1`);
  if (nodeEnv !== 'production') {
    console.log(`Swagger: http://localhost:${port}/docs`);
    console.log(`Login: http://localhost:${port}/api/v1/auth/login`);
    console.log(`Health: http://localhost:${port}/api/v1/health`);
  }
}

await bootstrap();
