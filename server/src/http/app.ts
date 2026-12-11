import { Hono, type Context } from 'hono';
import { bodyLimit } from 'hono/body-limit';
import type pg from 'pg';
import { z } from 'zod';
import { startEmailCode, verifyEmailCode } from '../auth/email-code.ts';
import type { VerifyGoogle } from '../auth/google.ts';
import type { Mailer } from '../auth/mailer.ts';
import { issueToken, revokeToken, tokenDays, userByToken, type User } from '../auth/tokens.ts';
import { deleteAccount, NotAllowed, userForIdentity } from '../auth/users.ts';
import { withSystem, withUser } from '../db/pool.ts';
import { sync, syncRequest } from '../training/sync.ts';
import { connector } from './connector.ts';
import { mcp } from './mcp.ts';
import { web } from './web.ts';

export interface AppOptions {
  pool: pg.Pool;
  publicUrl: string;
  mailer: Mailer;
  verifyGoogle: VerifyGoogle | undefined;
  googleWebClientId: string | undefined;
  connectorClientSecret: string | undefined;
  version?: string | undefined;
}

export const clientIp = (c: Context) => c.req.header('x-forwarded-for')?.split(',')[0]?.trim() || 'unknown';

const bearer = (c: Context) => /^Bearer (\S+)$/.exec(c.req.header('authorization')?.trim() ?? '')?.[1];

const userJson = (user: User) => ({ id: user.id, email: user.email, display_name: user.displayName });

export function createApp(options: AppOptions): Hono {
  const { pool } = options;
  const app = new Hono();

  app.get('/health', (c) => c.json({ ok: true, version: options.version ?? 'dev' }));

  /* ------------------------------------------------- sign-in for the app */

  const signedIn = async (c: Context, identity: Parameters<typeof userForIdentity>[1]) => {
    try {
      const issued = await withSystem(pool, async (db) => {
        const user = await userForIdentity(db, identity);
        return { user, ...(await issueToken(db, user.id, 'android', tokenDays.android)) };
      });
      return c.json({ token: issued.token, user: userJson(issued.user) });
    } catch (error) {
      if (error instanceof NotAllowed) return c.json({ error: 'not_allowed', message: error.message }, 403);
      throw error;
    }
  };

  app.post('/auth/google', async (c) => {
    if (!options.verifyGoogle) return c.json({ error: 'unavailable', message: 'Google sign-in is not set up: GOOGLE_WEB_CLIENT_ID' }, 503);
    const body = z.object({ id_token: z.string().min(1) }).safeParse(await c.req.json().catch(() => null));
    if (!body.success) return c.json({ error: 'invalid', message: 'send {"id_token": "..."}' }, 400);
    const identity = await options.verifyGoogle(body.data.id_token);
    if (!identity) return c.json({ error: 'invalid_token', message: 'the Google token is invalid or expired' }, 401);
    return signedIn(c, { provider: 'google', ...identity });
  });

  app.post('/auth/email/start', async (c) => {
    const body = z.object({ email: z.string().max(254) }).safeParse(await c.req.json().catch(() => null));
    if (!body.success) return c.json({ error: 'invalid', message: 'send {"email": "..."}' }, 400);
    const result = await withSystem(pool, (db) => startEmailCode(db, options.mailer, body.data.email, clientIp(c)));
    if (result.sent) return c.json({ sent: true });
    const status = { invalid: 400, not_allowed: 403, too_many: 429 } as const;
    return c.json({ error: result.reason }, status[result.reason]);
  });

  app.post('/auth/email/verify', async (c) => {
    const body = z.object({ email: z.string().max(254), code: z.string().max(20) }).safeParse(await c.req.json().catch(() => null));
    if (!body.success) return c.json({ error: 'invalid', message: 'send {"email": "...", "code": "123456"}' }, 400);
    const result = await withSystem(pool, (db) => verifyEmailCode(db, body.data.email, body.data.code));
    if (!result.ok) return c.json({ error: result.reason }, result.reason === 'wrong' ? 401 : 410);
    return signedIn(c, { provider: 'email', subject: result.email, email: result.email });
  });

  /* ------------------------------------------------------ the app's API */

  const api = new Hono<{ Variables: { user: User; token: string } }>();
  api.use(async (c, next) => {
    const token = bearer(c);
    const user = token && (await withSystem(pool, (db) => userByToken(db, token, (client) => client === 'android')));
    if (!token || !user) return c.json({ error: 'unauthenticated', message: 'sign in again' }, 401);
    c.set('user', user);
    c.set('token', token);
    await next();
  });

  api.get('/me', (c) => c.json(userJson(c.get('user'))));

  api.post('/sign-out', async (c) => {
    await withSystem(pool, (db) => revokeToken(db, c.get('token')));
    return c.body(null, 204);
  });

  // Play requires deleting the account from inside the app; the web page is /account/delete.
  api.delete('/me', async (c) => {
    await withSystem(pool, (db) => deleteAccount(db, c.get('user').id));
    return c.body(null, 204);
  });

  api.post('/sync', bodyLimit({ maxSize: 4 * 1024 * 1024, onError: (c) => c.json({ error: 'too_large', message: 'at most 4 MB per push' }, 413) }), async (c) => {
    const body = syncRequest.safeParse(await c.req.json().catch(() => null));
    if (!body.success) return c.json({ error: 'invalid', message: z.prettifyError(body.error) }, 400);
    try {
      return c.json(await withUser(pool, c.get('user').id, (db) => sync(db, c.get('user').id, body.data)));
    } catch (error) {
      if (error instanceof RangeError) return c.json({ error: 'too_large', message: error.message }, 413);
      // A child whose parent never came: the push is refused whole and nothing is kept.
      if ((error as { code?: string }).code === '23503') return c.json({ error: 'missing_parent', message: (error as Error).message }, 409);
      throw error;
    }
  });

  app.route('/api', api);

  /* ------------------------------------------- web pages, connector, MCP */

  app.route('/', web(options));
  app.route('/', connector({ pool, publicUrl: options.publicUrl, clientSecret: options.connectorClientSecret }));
  app.route('/mcp', mcp({ pool, publicUrl: options.publicUrl }));

  app.onError((error, c) => {
    console.error(error);
    return c.json({ error: 'internal', message: 'something went wrong on the server' }, 500);
  });

  return app;
}
