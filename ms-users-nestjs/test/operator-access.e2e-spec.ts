import { RequestMethod } from '@nestjs/common';
import { ModulesContainer } from '@nestjs/core';
import request from 'supertest';
import { type Harness, startHarness } from './support/harness.js';

type Verb = 'GET' | 'POST' | 'PATCH' | 'DELETE' | 'PUT';
const U = '11111111-1111-4111-8111-111111111111';

/** Routes an operator must be refused (403). Path params use :name; they are filled with UUIDs. */
const forbiddenForOperator: [Verb, string][] = [
  ['POST', '/users'],
  ['POST', '/users/username-preview'],
  ['GET', '/users'],
  ['GET', '/users/cedula/:cedula'],
  ['GET', '/users/me'],
  ['PATCH', '/users/me'],
  ['PATCH', '/users/me/password'],
  ['GET', '/users/:id'],
  ['GET', '/users/:id/avatar'],
  ['PATCH', '/users/:id'],
  ['PATCH', '/users/:id/password'],
  ['DELETE', '/users/:id'],
  ['POST', '/roles'],
  ['GET', '/roles'],
  ['GET', '/roles/:id'],
  ['PATCH', '/roles/:id'],
  ['DELETE', '/roles/:id'],
  ['POST', '/user-roles'],
  ['GET', '/user-roles/user/:userId'],
  ['PATCH', '/user-roles/:userId/:roleId'],
  ['DELETE', '/user-roles/:userId/:roleId'],
  ['POST', '/modulos'],
  ['GET', '/modulos'],
  ['GET', '/modulos/:id'],
  ['PATCH', '/modulos/:id'],
  ['DELETE', '/modulos/:id'],
  ['POST', '/roles/:roleId/modulos'],
  ['GET', '/roles/:roleId/modulos'],
  ['PATCH', '/roles/:roleId/modulos/:moduloId'],
  ['DELETE', '/roles/:roleId/modulos/:moduloId'],
  ['GET', '/modulos/:moduloId/menus'],
  ['GET', '/modulos/:moduloId/menus/:id'],
  ['POST', '/modulos/:moduloId/menus'],
  ['PATCH', '/modulos/:moduloId/menus/:id'],
  ['DELETE', '/modulos/:moduloId/menus/:id'],
  ['GET', '/menus/mis-roles'],
  ['GET', '/roles/:roleId/menu'],
];

/** Authentication endpoints an operator is allowed to use. */
const authenticationRoutes: [Verb, string][] = [
  ['GET', '/auth/google'],
  ['GET', '/auth/google/callback'],
  ['POST', '/auth/google/complete'],
  ['POST', '/auth/google/register'],
  ['POST', '/auth/email-code/verify'],
  ['POST', '/auth/login'],
  ['GET', '/auth/me'],
  ['POST', '/auth/logout'],
  ['POST', '/users/register'],
];

/** Service-token routes outside the /api prefix. A user bearer token, operator included, is not accepted. */
const internalRoutes: [Verb, string][] = [['GET', '/internal/v1/users/:userId']];

const key = (verb: string, path: string) => `${verb} ${path}`;

function fill(path: string): string {
  return path.replace(/:cedula/, '1712345675').replace(/:[A-Za-z]+/g, U);
}

describe('Operator access (e2e)', () => {
  let h: Harness;
  let operator: { id: string; token: string };
  let admin: { id: string; token: string };
  let client: { id: string; token: string };

  beforeAll(async () => {
    h = await startHarness();
    operator = await h.createUser('op1', ['OPERADOR']);
    admin = await h.createUser('adm1', ['ADMIN']);
    client = await h.createUser('cli1', ['CLIENTE']);
  });

  afterAll(async () => {
    await h?.stop();
  });

  const call = (verb: Verb, path: string, token: string) =>
    request(h.app.getHttpServer())[verb.toLowerCase() as 'get'](`/api/v1${fill(path)}`).set('Authorization', `Bearer ${token}`).send({});

  it('every route of the service is classified', () => {
    const verbs: Record<number, Verb> = {
      [RequestMethod.GET]: 'GET',
      [RequestMethod.POST]: 'POST',
      [RequestMethod.PATCH]: 'PATCH',
      [RequestMethod.DELETE]: 'DELETE',
      [RequestMethod.PUT]: 'PUT',
    };
    const discovered = new Set<string>();
    const controllers = [...h.app.get(ModulesContainer).values()].flatMap(module => [...module.controllers.values()]);
    for (const wrapper of controllers) {
      const type = wrapper.metatype as (new () => object) | null;
      if (!type || type.name === 'AppController') continue;
      const base = Reflect.getMetadata('path', type) as string;
      for (const name of Object.getOwnPropertyNames(type.prototype)) {
        const handler = (type.prototype as Record<string, unknown>)[name] as object;
        const method = Reflect.getMetadata('method', handler) as number | undefined;
        if (method === undefined) continue;
        const path = Reflect.getMetadata('path', handler) as string;
        discovered.add(key(verbs[method], `/${[base, path].filter(part => part && part !== '/').join('/')}`));
      }
    }
    const classified = new Set([...forbiddenForOperator, ...authenticationRoutes, ...internalRoutes].map(([v, p]) => key(v, p)));
    expect([...discovered].filter(route => !classified.has(route))).toEqual([]);
    expect([...classified].filter(route => !discovered.has(route))).toEqual([]);
  });

  it.each(forbiddenForOperator)('forbids an operator on %s %s', async (verb, path) => {
    const response = await call(verb, path, operator.token);
    expect(response.status).toBe(403);
  });

  it.each(internalRoutes)('does not accept an operator bearer token on %s %s', async (verb, path) => {
    const response = await request(h.app.getHttpServer())
      [verb.toLowerCase() as 'get'](fill(path))
      .set('Authorization', `Bearer ${operator.token}`);
    expect(response.status).toBe(401);
  });

  it('lets an operator read its own identity', async () => {
    const response = await call('GET', '/auth/me', operator.token);
    expect(response.status).toBe(200);
    expect(response.body.roles).toEqual(['OPERADOR']);
  });

  it('lets an operator log out', async () => {
    const other = await h.createUser('op2', ['OPERADOR']);
    await call('POST', '/auth/logout', other.token).expect(204);
  });

  it.each([
    ['GET', '/users'],
    ['GET', '/roles'],
    ['GET', '/modulos'],
    ['GET', '/users/me'],
    ['GET', '/menus/mis-roles'],
    ['GET', '/auth/me'],
  ] as [Verb, string][])('keeps ADMIN access on %s %s', async (verb, path) => {
    const response = await call(verb, path, admin.token);
    expect(response.status).toBe(200);
  });

  it.each([
    ['GET', '/users/me'],
    ['GET', '/menus/mis-roles'],
    ['GET', '/auth/me'],
  ] as [Verb, string][])('keeps CLIENTE access on %s %s', async (verb, path) => {
    const response = await call(verb, path, client.token);
    expect(response.status).toBe(200);
  });

  it('keeps CLIENTE out of administration endpoints', async () => {
    const response = await call('GET', '/users', client.token);
    expect(response.status).toBe(403);
  });
});
