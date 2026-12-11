import { createHash, timingSafeEqual } from 'node:crypto';
import { Hono, type Context } from 'hono';
import type pg from 'pg';
import { equalSecret, hash, newSecret, replaceToken, tokenDays } from '../auth/tokens.ts';
import { withSystem, type Db } from '../db/pool.ts';
import { escapeHtml, page, signedInUser } from './web.ts';

// OAuth for the MCP server, ported from AnnuraDesk (apps/api/src/http/connector.ts): one fixed
// client with a secret, set in Claude under "Add custom connector > Advanced settings", PKCE S256,
// and the service's own sign-in proving who connects. Nobody registers another client.

export const connectorClientId = 'treino';
const claudeHosts = ['claude.ai', 'claude.com'];
const codeMinutes = 10;

function allowedRedirect(value: string | undefined): URL | undefined {
  let url: URL;
  try {
    url = new URL(value ?? '');
  } catch {
    return undefined;
  }
  if (url.hash || url.username || url.password || url.protocol !== 'https:') return undefined;
  return claudeHosts.some((host) => url.hostname === host || url.hostname.endsWith(`.${host}`)) ? url : undefined;
}

function withParams(base: URL | string, params: Record<string, string | undefined>): string {
  const url = new URL(base);
  for (const [name, value] of Object.entries(params)) if (value !== undefined) url.searchParams.set(name, value);
  return url.toString();
}

interface AuthorizationRequest {
  redirectUri: string;
  codeChallenge: string;
  state: string | undefined;
}

type Read = { request: AuthorizationRequest } | { refusal: (c: Context) => Response };

function readRequest(params: Record<string, string | undefined>): Read {
  if (params.client_id !== connectorClientId) {
    return { refusal: (c) => c.text(`client_id is not ${connectorClientId}: set it in the connector's settings in Claude`, 400) };
  }
  const redirect = allowedRedirect(params.redirect_uri);
  if (!redirect) return { refusal: (c) => c.text('redirect_uri is not allowed: a code is sent only to claude.ai or claude.com', 400) };
  const state = params.state || undefined;
  const back = (error: string, description: string) => ({
    refusal: (c: Context) => c.redirect(withParams(redirect, { error, error_description: description, state }), 302),
  });
  if (params.response_type !== 'code') return back('unsupported_response_type', 'use response_type=code');
  if (!params.code_challenge || params.code_challenge_method !== 'S256') return back('invalid_request', 'PKCE with code_challenge_method=S256 is required');
  return { request: { redirectUri: params.redirect_uri!, codeChallenge: params.code_challenge, state } };
}

function consentPage(email: string, request: AuthorizationRequest): string {
  const fields: Record<string, string> = {
    client_id: connectorClientId,
    response_type: 'code',
    redirect_uri: request.redirectUri,
    code_challenge: request.codeChallenge,
    code_challenge_method: 'S256',
    ...(request.state !== undefined && { state: request.state }),
  };
  const hidden = Object.entries(fields)
    .map(([name, value]) => `<input type="hidden" name="${escapeHtml(name)}" value="${escapeHtml(value)}">`)
    .join('');
  return page(
    'Conectar o Claude ao Treino',
    `<h1>Conectar o Claude ao Treino</h1>
<p>O Claude vai ver e alterar seus treinos como ${escapeHtml(email)}.</p>
<form method="post" action="/authorize">
  ${hidden}
  <button type="submit" name="decision" value="allow">Permitir</button>
  <button class="secondary" type="submit" name="decision" value="deny">Cancelar</button>
</form>`,
  );
}

async function issueCode(db: Db, grant: { userId: string; codeChallenge: string; redirectUri: string }): Promise<string> {
  await db.query('delete from connector_codes where expires_at <= now()');
  const code = newSecret();
  await db.query(
    `insert into connector_codes (code_hash, user_id, code_challenge, redirect_uri, client_id, expires_at)
     values ($1, $2, $3, $4, $5, now() + make_interval(mins => $6))`,
    [hash(code), grant.userId, grant.codeChallenge, grant.redirectUri, connectorClientId, codeMinutes],
  );
  return code;
}

// Spent by the first exchange whatever its outcome, so a failed check cannot be retried.
async function redeemCode(db: Db, code: string) {
  const { rows } = await db.query<{ userId: string; codeChallenge: string; redirectUri: string; live: boolean }>(
    `delete from connector_codes where code_hash = $1
     returning user_id as "userId", code_challenge as "codeChallenge", redirect_uri as "redirectUri", expires_at > now() as live`,
    [hash(code)],
  );
  const row = rows[0];
  return row?.live ? row : undefined;
}

export function verifierMatches(verifier: string, challenge: string): boolean {
  const computed = Buffer.from(createHash('sha256').update(verifier).digest('base64url'));
  const expected = Buffer.from(challenge);
  return computed.length === expected.length && timingSafeEqual(computed, expected);
}

export function connector({ pool, publicUrl, clientSecret }: { pool: pg.Pool; publicUrl: string; clientSecret: string | undefined }): Hono {
  const app = new Hono();
  const origin = new URL(publicUrl).origin;

  const resourceMetadata = (c: Context) => c.json({ resource: `${publicUrl}/mcp`, authorization_servers: [publicUrl], bearer_methods_supported: ['header'] });
  const serverMetadata = (c: Context) =>
    c.json({
      issuer: publicUrl,
      authorization_endpoint: `${publicUrl}/authorize`,
      token_endpoint: `${publicUrl}/token`,
      response_types_supported: ['code'],
      grant_types_supported: ['authorization_code'],
      code_challenge_methods_supported: ['S256'],
      token_endpoint_auth_methods_supported: ['client_secret_post', 'client_secret_basic'],
    });
  app.get('/.well-known/oauth-protected-resource', resourceMetadata);
  app.get('/.well-known/oauth-protected-resource/mcp', resourceMetadata);
  app.get('/.well-known/oauth-authorization-server', serverMetadata);
  app.get('/.well-known/oauth-authorization-server/mcp', serverMetadata);

  app.get('/authorize', async (c) => {
    const read = readRequest(c.req.query());
    if ('refusal' in read) return read.refusal(c);
    const user = await signedInUser(pool, c);
    if (!user) {
      const here = new URL(c.req.url);
      return c.redirect(`/login?${new URLSearchParams({ then: `${here.pathname}${here.search}` })}`, 302);
    }
    return c.html(consentPage(user.email, read.request));
  });

  app.post('/authorize', async (c) => {
    const site = c.req.header('sec-fetch-site');
    if (site !== 'same-origin' && !(site === undefined && c.req.header('origin') === origin)) {
      return c.text('the connection is allowed only from its own page: start again from Claude', 403);
    }
    const form = await c.req.parseBody();
    const params = Object.fromEntries(Object.entries(form).flatMap(([name, value]) => (typeof value === 'string' ? [[name, value]] : [])));
    const read = readRequest(params);
    if ('refusal' in read) return read.refusal(c);
    const { redirectUri, codeChallenge, state } = read.request;
    const user = await signedInUser(pool, c);
    if (!user) return c.text('not signed in any more: start again from Claude', 401);
    if (params.decision !== 'allow') return c.redirect(withParams(redirectUri, { error: 'access_denied', error_description: 'the person cancelled', state }), 303);
    const code = await withSystem(pool, (db) => issueCode(db, { userId: user.id, codeChallenge, redirectUri }));
    return c.redirect(withParams(redirectUri, { code, state }), 303);
  });

  app.post('/token', async (c) => {
    c.header('cache-control', 'no-store');
    const fail = (status: 400 | 401 | 503, error: string, description: string) => c.json({ error, error_description: description }, status);
    if (!clientSecret) return fail(503, 'temporarily_unavailable', 'CONNECTOR_CLIENT_SECRET is not set on the server');
    const form = await c.req.parseBody();
    const field = (name: string) => (typeof form[name] === 'string' ? form[name] : undefined);
    let client = { id: field('client_id'), secret: field('client_secret') };
    const basic = /^Basic (.+)$/.exec(c.req.header('authorization') ?? '');
    if (basic) {
      const decoded = Buffer.from(basic[1]!, 'base64').toString('utf8');
      const colon = decoded.indexOf(':');
      try {
        if (colon >= 0) client = { id: decodeURIComponent(decoded.slice(0, colon)), secret: decodeURIComponent(decoded.slice(colon + 1)) };
      } catch {
        client = { id: undefined, secret: undefined };
      }
    }
    if (client.id !== connectorClientId || !equalSecret(client.secret ?? '', clientSecret)) {
      c.header('www-authenticate', 'Basic');
      return fail(401, 'invalid_client', `the client is ${connectorClientId} with the secret CONNECTOR_CLIENT_SECRET holds`);
    }
    if (field('grant_type') !== 'authorization_code') return fail(400, 'unsupported_grant_type', 'use grant_type=authorization_code');
    const grant = await withSystem(pool, (db) => redeemCode(db, field('code') ?? ''));
    if (!grant) return fail(400, 'invalid_grant', 'the code is unknown, used or expired: connect again from Claude');
    const redirectUri = field('redirect_uri');
    if (redirectUri !== undefined && redirectUri !== grant.redirectUri) return fail(400, 'invalid_grant', 'redirect_uri is not the one the code was issued for');
    if (!verifierMatches(field('code_verifier') ?? '', grant.codeChallenge)) return fail(400, 'invalid_grant', 'code_verifier does not match the code_challenge');
    const issued = await withSystem(pool, (db) =>
      replaceToken(db, grant.userId, `${connectorClientId}:${new URL(grant.redirectUri).hostname}`, tokenDays.connector),
    );
    return c.json({ access_token: issued.token, token_type: 'Bearer', expires_in: Math.floor((issued.expiresAt.getTime() - Date.now()) / 1000) });
  });

  return app;
}
