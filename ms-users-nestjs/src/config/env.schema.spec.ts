import { envSchema } from './env.schema.js';

const base = {
  DB_HOST: 'localhost',
  DB_USERNAME: 'u',
  DB_PASSWORD: 'a-password-with-12-chars',
  DB_DATABASE: 'd',
  JWT_SECRET: 'j'.repeat(32),
};

describe('envSchema USERS_SERVICE_TOKEN', () => {
  it('is optional and an empty value counts as unset', () => {
    expect(envSchema.parse(base).USERS_SERVICE_TOKEN).toBeUndefined();
    expect(envSchema.parse({ ...base, USERS_SERVICE_TOKEN: '' }).USERS_SERVICE_TOKEN).toBeUndefined();
  });

  it('requires at least 32 characters when present', () => {
    expect(envSchema.safeParse({ ...base, USERS_SERVICE_TOKEN: 'short' }).success).toBe(false);
    expect(envSchema.safeParse({ ...base, USERS_SERVICE_TOKEN: 't'.repeat(32) }).success).toBe(true);
  });
});
