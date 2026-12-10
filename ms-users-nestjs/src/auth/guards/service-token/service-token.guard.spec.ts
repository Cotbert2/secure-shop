import { UnauthorizedException, type ExecutionContext } from '@nestjs/common';
import { ServiceTokenGuard } from './service-token.guard.js';

const TOKEN = 'a-service-token-that-has-at-least-32-chars';

function guardFor(configured: string | undefined) {
  return new ServiceTokenGuard({ get: () => configured } as never);
}

function contextWith(header: string | string[] | undefined): ExecutionContext {
  return {
    switchToHttp: () => ({ getRequest: () => ({ headers: header === undefined ? {} : { 'x-service-token': header } }) }),
  } as unknown as ExecutionContext;
}

describe('ServiceTokenGuard', () => {
  it('accepts the configured token', () => {
    expect(guardFor(TOKEN).canActivate(contextWith(TOKEN))).toBe(true);
  });

  it.each([[undefined], [''], ['wrong'], [`${TOKEN}x`], [TOKEN.slice(1)], [[TOKEN, TOKEN]]])(
    'rejects %j',
    header => {
      expect(() => guardFor(TOKEN).canActivate(contextWith(header))).toThrow(UnauthorizedException);
    },
  );

  it.each([[undefined], ['']])('rejects everything when the token is configured as %j', configured => {
    expect(() => guardFor(configured).canActivate(contextWith(TOKEN))).toThrow(UnauthorizedException);
    expect(() => guardFor(configured).canActivate(contextWith(''))).toThrow(UnauthorizedException);
  });

  it('uses the same generic message for every failure', () => {
    const messages = [contextWith(undefined), contextWith('wrong')].map(context => {
      try {
        guardFor(TOKEN).canActivate(context);
      } catch (error) {
        return (error as UnauthorizedException).message;
      }
    });
    expect(new Set(messages).size).toBe(1);
  });
});
