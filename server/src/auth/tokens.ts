import { createHash, randomBytes, randomInt, timingSafeEqual } from 'node:crypto';
import type { Db } from '../db/pool.ts';

export const hash = (value: string) => createHash('sha256').update(value).digest('base64url');
export const newSecret = () => randomBytes(32).toString('base64url');
export const newCode = () => String(randomInt(0, 1_000_000)).padStart(6, '0');

export function equalSecret(given: string, expected: string): boolean {
  const left = Buffer.from(given);
  const right = Buffer.from(expected);
  return left.length === right.length && timingSafeEqual(left, right);
}

// How long each kind of token lasts. The phone stays signed in for a year of use: every use
// pushes the end forward (touch), so only a phone left unused for a year signs in again.
export const tokenDays = { android: 365, web: 30, connector: 30 } as const;

export interface User {
  id: string;
  email: string;
  displayName: string | null;
}

export async function issueToken(db: Db, userId: string, client: string, days: number): Promise<{ token: string; expiresAt: Date }> {
  const token = newSecret();
  const { rows } = await db.query<{ expires_at: Date }>(
    `insert into api_tokens (token_hash, user_id, client, expires_at)
     values ($1, $2, $3, now() + make_interval(days => $4)) returning expires_at`,
    [hash(token), userId, client, days],
  );
  return { token, expiresAt: rows[0]!.expires_at };
}

// A connector holds one token per person and host: connecting again replaces it.
export async function replaceToken(db: Db, userId: string, client: string, days: number) {
  await db.query('delete from api_tokens where user_id = $1 and client = $2', [userId, client]);
  return issueToken(db, userId, client, days);
}

export async function userByToken(db: Db, token: string, accept: (client: string) => boolean): Promise<User | undefined> {
  const { rows } = await db.query<User & { client: string }>(
    `select u.id, u.email, u.display_name as "displayName", t.client
       from api_tokens t join users u on u.id = t.user_id
      where t.token_hash = $1 and t.expires_at > now()`,
    [hash(token)],
  );
  const row = rows[0];
  if (!row || !accept(row.client)) return undefined;
  await db.query(
    `update api_tokens set last_used_at = now(),
            expires_at = case when client = 'android' then now() + interval '365 days' else expires_at end
      where token_hash = $1 and (last_used_at is null or last_used_at < now() - interval '1 hour')`,
    [hash(token)],
  );
  return { id: row.id, email: row.email, displayName: row.displayName };
}

export async function revokeToken(db: Db, token: string): Promise<void> {
  await db.query('delete from api_tokens where token_hash = $1', [hash(token)]);
}
