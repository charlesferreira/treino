import { WebStandardStreamableHTTPServerTransport } from '@modelcontextprotocol/sdk/server/webStandardStreamableHttp.js';
import { Hono } from 'hono';
import type pg from 'pg';
import { userByToken } from '../auth/tokens.ts';
import { withSystem } from '../db/pool.ts';
import { createMcpServer } from '../mcp/server.ts';
import { connectorClientId } from './connector.ts';

// Stateless: each request carries its bearer and gets one JSON answer. Nothing is held open, so
// an idle connector costs nothing (a held GET stream was the whole Cloud Run bill of charles-os).
export function mcp({ pool, publicUrl }: { pool: pg.Pool; publicUrl: string }): Hono {
  const app = new Hono();
  const challenge = (error?: string) =>
    `Bearer resource_metadata="${publicUrl}/.well-known/oauth-protected-resource"${error ? `, error="${error}"` : ''}`;

  app.get('/', (c) => c.json({ error: 'method_not_allowed', message: 'this server sends nothing outside an answer: POST' }, 405));
  app.delete('/', (c) => c.json({ error: 'method_not_allowed', message: 'there is no session to end' }, 405));

  app.post('/', async (c) => {
    const token = /^Bearer (\S+)$/.exec(c.req.header('authorization')?.trim() ?? '')?.[1];
    if (!token) {
      c.header('www-authenticate', challenge());
      return c.json({ error: 'unauthenticated', message: 'send a bearer token: connect from Claude' }, 401);
    }
    // Only a connector's token: the phone's and the browser's do not open the MCP.
    const user = await withSystem(pool, (db) => userByToken(db, token, (client) => client.startsWith(`${connectorClientId}:`)));
    if (!user) {
      c.header('www-authenticate', challenge('invalid_token'));
      return c.json({ error: 'unauthenticated', message: 'the token is unknown or expired: connect again from Claude' }, 401);
    }
    const server = createMcpServer(pool, user);
    const transport = new WebStandardStreamableHTTPServerTransport({ enableJsonResponse: true });
    await server.connect(transport);
    try {
      return await transport.handleRequest(c.req.raw);
    } finally {
      await server.close();
    }
  });

  return app;
}
