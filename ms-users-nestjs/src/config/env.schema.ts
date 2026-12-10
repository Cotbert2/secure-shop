import { z } from 'zod';
import { DEFAULT_AUTH_ME_RATE_LIMIT_MAX } from './rate-limits.js';
import { isValidTrustProxy } from './trust-proxy.js';

const optionalSecret = z.preprocess(value => value === '' ? undefined : value, z.string().min(1).optional());

export const envSchema = z.object({
  NODE_ENV: z
    .enum(['development', 'test', 'production'])
    .default('development'),

  PORT: z.coerce.number().int().min(1).max(65535).default(3001),

  CORS_ORIGINS: z.string().default('http://localhost:3000'),

  /*
   * Proxies whose X-Forwarded-For is believed: a hop count ("1" = the
   * connecting peer), or a list of IPs, CIDR subnets and loopback / linklocal /
   * uniquelocal. Unset means no proxy is trusted. "true" is rejected on
   * purpose: it would trust every hop, including the client.
   */
  TRUST_PROXY: z
    .string()
    .refine(isValidTrustProxy, 'TRUST_PROXY must be a hop count or a list of IPs, subnets and loopback/linklocal/uniquelocal')
    .optional(),

  DB_HOST: z.string().min(1),

  DB_PORT: z.coerce.number().int().min(1).max(65535).default(5432),

  DB_USERNAME: z.string().min(1),

  DB_PASSWORD: z.string().min(12),

  DB_DATABASE: z.string().min(1),

  DB_SSL: z.enum(['true', 'false']).default('false'),

  RATE_LIMIT_TTL_MS: z.coerce.number().int().positive().default(60000),

  RATE_LIMIT_MAX: z.coerce.number().int().positive().default(100),

  RATE_LIMIT_BLOCK_MS: z.coerce.number().int().positive().default(60000),

  /*
   * Token introspection (GET /auth/me) is called for every request by the
   * gateway and the other services, so it has its own, higher limit per
   * minute and IP.
   */
  AUTH_ME_RATE_LIMIT_MAX: z.coerce.number().int().positive().default(DEFAULT_AUTH_ME_RATE_LIMIT_MAX),

  /*
   * JWT
   */

  JWT_SECRET: z
    .string()
    .min(32, 'JWT_SECRET debe tener al menos 32 caracteres'),

  JWT_EXPIRES_IN_SECONDS: z.coerce
    .number()
    .int()
    .min(60)
    .max(3600)
    .default(900),

  JWT_ISSUER: z.string().min(1).default('user-service'),

  JWT_AUDIENCE: z.string().min(1).default('secure-shop-api'),

  /*
   * Shared secret for /internal/v1 calls from other services.
   * Without it every internal request is rejected.
   */
  USERS_SERVICE_TOKEN: z.preprocess(
    value => value === '' ? undefined : value,
    z.string().min(32, 'USERS_SERVICE_TOKEN debe tener al menos 32 caracteres').optional(),
  ),

  GOOGLE_CLIENT_ID: optionalSecret,
  GOOGLE_CLIENT_SECRET: optionalSecret,
  GOOGLE_REDIRECT_URI: z.url().default('http://localhost:3001/api/v1/auth/google/callback'),
  AUTH_FRONTEND_URL: z.url().default('http://localhost:3000'),
  GMAIL_SENDER_EMAIL: z.preprocess(value => value === '' ? undefined : value, z.email().optional()),
  GMAIL_REFRESH_TOKEN: optionalSecret,
  DEMO_ACCESS_CODE: z.preprocess(value => value === '' ? undefined : value, z.string().regex(/^[0-9]{6}$/).optional()),
  EMAIL_MFA_ENABLED: z.enum(['true', 'false']).default('false'),
}).superRefine((configuration, context) => {
  const needs = configuration.EMAIL_MFA_ENABLED === 'true'
    ? (['GMAIL_SENDER_EMAIL', 'GMAIL_REFRESH_TOKEN', 'GOOGLE_CLIENT_ID', 'GOOGLE_CLIENT_SECRET'] as const)
    : [];
  for (const key of needs) {
    if (!configuration[key]) context.addIssue({ code: 'custom', path: [key], message: 'Requerido para enviar códigos por Gmail' });
  }
});
