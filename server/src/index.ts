import { serve } from '@hono/node-server';
import { googleVerifier } from './auth/google.ts';
import { logMailer, resendMailer } from './auth/mailer.ts';
import { readConfig } from './config.ts';
import { assertRowSecurity, createPool } from './db/pool.ts';
import { createApp } from './http/app.ts';

const config = readConfig();
const pool = createPool(config.databaseUrl);
await assertRowSecurity(pool);

const app = createApp({
  pool,
  publicUrl: config.publicUrl,
  mailer: config.resend ? resendMailer(config.resend.apiKey, config.resend.from) : logMailer,
  verifyGoogle: config.google ? googleVerifier(config.google.webClientId) : undefined,
  googleWebClientId: config.google?.webClientId,
  connectorClientSecret: config.connectorClientSecret,
  version: process.env.APP_VERSION,
});

const server = serve({ fetch: app.fetch, port: config.port }, ({ port }) => console.log(`treino-server on :${port}`));
process.on('SIGTERM', () => {
  server.close();
  void pool.end();
});
