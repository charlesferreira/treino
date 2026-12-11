import type { Hono } from 'hono';
import type { Mailer } from '../src/auth/mailer.ts';
import type { GoogleIdentity } from '../src/auth/google.ts';
import { createApp } from '../src/http/app.ts';
import { createDatabase, type TestDatabase } from './db.ts';

export const publicUrl = 'https://treino.example.run.app';
export const connectorSecret = 'connector-secret-00000001';

export interface Harness {
  db: TestDatabase;
  app: Hono;
  mail: { to: string; code: string }[];
  google: Map<string, GoogleIdentity>;
  allow(email: string): Promise<void>;
  signIn(email: string): Promise<{ token: string; userId: string }>;
  drop(): Promise<void>;
}

export async function harness(): Promise<Harness> {
  const db = await createDatabase();
  const mail: { to: string; code: string }[] = [];
  const google = new Map<string, GoogleIdentity>();
  const mailer: Mailer = { sendCode: async (to, code) => void mail.push({ to, code }) };
  const app = createApp({
    pool: db.app,
    publicUrl,
    mailer,
    verifyGoogle: async (token) => google.get(token),
    googleWebClientId: 'web-client-00000001',
    connectorClientSecret: connectorSecret,
  });
  const allow = async (email: string) => void (await db.owner.query('insert into allowed_emails (email) values ($1) on conflict do nothing', [email]));
  const json = (body: unknown) => ({ method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) });
  return {
    db,
    app,
    mail,
    google,
    allow,
    async signIn(email) {
      await allow(email);
      await app.request('/auth/email/start', json({ email }));
      const code = mail.filter((m) => m.to === email).at(-1)!.code;
      const res = await app.request('/auth/email/verify', json({ email, code }));
      const body = (await res.json()) as { token: string; user: { id: string } };
      return { token: body.token, userId: body.user.id };
    },
    drop: () => db.drop(),
  };
}

export const post = (body: unknown, token?: string) => ({
  method: 'POST',
  headers: { 'content-type': 'application/json', ...(token && { authorization: `Bearer ${token}` }) },
  body: JSON.stringify(body),
});
