import { envSchema } from './env.schema.js';
import { parseTrustProxy } from './trust-proxy.js';

const base = {
  DB_HOST: 'localhost',
  DB_USERNAME: 'u',
  DB_PASSWORD: 'a-password-with-12-chars',
  DB_DATABASE: 'd',
  JWT_SECRET: 'j'.repeat(32),
};

describe('parseTrustProxy', () => {
  it('leaves proxy trust off when the value is unset or empty', () => {
    expect(parseTrustProxy(undefined)).toBeUndefined();
    expect(parseTrustProxy('')).toBeUndefined();
    expect(parseTrustProxy('  ')).toBeUndefined();
  });

  it('turns a purely numeric value into a hop count', () => {
    expect(parseTrustProxy('1')).toBe(1);
    expect(parseTrustProxy(' 2 ')).toBe(2);
  });

  it('keeps an address, subnet or keyword list as a string', () => {
    expect(parseTrustProxy('172.18.0.0/16')).toBe('172.18.0.0/16');
    expect(parseTrustProxy('loopback, 10.0.0.1')).toBe('loopback, 10.0.0.1');
  });
});

describe('envSchema TRUST_PROXY', () => {
  it.each(['1', '2', '172.18.0.0/16', '10.0.0.1', 'loopback', 'loopback, uniquelocal', '::1', 'fd00::/8'])(
    'accepts %s',
    (value) => {
      expect(envSchema.safeParse({ ...base, TRUST_PROXY: value }).success).toBe(true);
    },
  );

  it.each(['true', 'false', '-1', '1.5', 'abc', '300.1.1.1', '10.0.0.0/99', '1,', 'all'])(
    'rejects %s',
    (value) => {
      expect(envSchema.safeParse({ ...base, TRUST_PROXY: value }).success).toBe(false);
    },
  );

  it('is optional', () => {
    expect(envSchema.safeParse(base).success).toBe(true);
    expect(envSchema.safeParse({ ...base, TRUST_PROXY: '' }).success).toBe(true);
  });
});
