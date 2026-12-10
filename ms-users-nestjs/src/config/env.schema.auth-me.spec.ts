import { DEFAULT_AUTH_ME_RATE_LIMIT_MAX } from './rate-limits.js';
import { envSchema } from './env.schema.js';

const base = {
  DB_HOST: 'localhost',
  DB_USERNAME: 'u',
  DB_PASSWORD: 'a-password-with-12-chars',
  DB_DATABASE: 'd',
  JWT_SECRET: 'j'.repeat(32),
};

describe('envSchema AUTH_ME_RATE_LIMIT_MAX', () => {
  it('defaults to a limit far above the generic one', () => {
    const parsed = envSchema.parse(base);
    expect(parsed.AUTH_ME_RATE_LIMIT_MAX).toBe(DEFAULT_AUTH_ME_RATE_LIMIT_MAX);
    expect(parsed.AUTH_ME_RATE_LIMIT_MAX).toBe(1000);
    expect(parsed.AUTH_ME_RATE_LIMIT_MAX).toBeGreaterThan(parsed.RATE_LIMIT_MAX);
  });

  it('accepts a positive integer and rejects anything else', () => {
    expect(envSchema.parse({ ...base, AUTH_ME_RATE_LIMIT_MAX: '50' }).AUTH_ME_RATE_LIMIT_MAX).toBe(50);
    expect(envSchema.safeParse({ ...base, AUTH_ME_RATE_LIMIT_MAX: '0' }).success).toBe(false);
    expect(envSchema.safeParse({ ...base, AUTH_ME_RATE_LIMIT_MAX: 'abc' }).success).toBe(false);
  });
});
