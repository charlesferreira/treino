import type { Db } from '../db/pool.ts';
import type { Mailer } from './mailer.ts';
import { equalSecret, hash, newCode } from './tokens.ts';
import { isAllowed, normalizeEmail } from './users.ts';

export const codeMinutes = 10;
export const maxAttempts = 5;
// Sends allowed in the last hour. Every account is on a short list, so a limit this low costs
// no one anything, and nobody can use the server to flood an inbox.
export const sendsPerEmailHour = 5;
export const sendsPerIpHour = 20;

export type StartResult = { sent: true } | { sent: false; reason: 'not_allowed' | 'too_many' | 'invalid' };

const emailPattern = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

export async function startEmailCode(db: Db, mailer: Mailer, rawEmail: string, ip: string): Promise<StartResult> {
  const email = normalizeEmail(rawEmail);
  if (!emailPattern.test(email) || email.length > 254) return { sent: false, reason: 'invalid' };
  const { rows } = await db.query<{ by_email: number; by_ip: number }>(
    `select count(*) filter (where email = $1)::int as by_email, count(*) filter (where ip = $2)::int as by_ip
       from email_sends where sent_at > now() - interval '1 hour' and (email = $1 or ip = $2)`,
    [email, ip],
  );
  const counts = rows[0]!;
  if (counts.by_email >= sendsPerEmailHour || counts.by_ip >= sendsPerIpHour) return { sent: false, reason: 'too_many' };
  await db.query('insert into email_sends (email, ip) values ($1, $2)', [email, ip]);
  await db.query("delete from email_sends where sent_at < now() - interval '1 day'");
  // Only the list gets a code. The answer says so: with a list of two people, hiding who is on
  // it would only confuse the one person who typed the address wrong.
  if (!(await isAllowed(db, email))) return { sent: false, reason: 'not_allowed' };
  const code = newCode();
  await db.query(
    `insert into email_codes (email, code_hash, attempts, expires_at) values ($1, $2, 0, now() + make_interval(mins => $3))
     on conflict (email) do update set code_hash = excluded.code_hash, attempts = 0, expires_at = excluded.expires_at`,
    [email, hash(code), codeMinutes],
  );
  await mailer.sendCode(email, code);
  return { sent: true };
}

export type VerifyResult = { ok: true; email: string } | { ok: false; reason: 'wrong' | 'expired' | 'too_many' };

// A wrong code counts an attempt; the fifth wrong one spends the code.
export async function verifyEmailCode(db: Db, rawEmail: string, code: string): Promise<VerifyResult> {
  const email = normalizeEmail(rawEmail);
  const { rows } = await db.query<{ code_hash: string; attempts: number; live: boolean }>(
    'select code_hash, attempts, expires_at > now() as live from email_codes where email = $1 for update',
    [email],
  );
  const row = rows[0];
  if (!row || !row.live) return { ok: false, reason: 'expired' };
  if (row.attempts >= maxAttempts) return { ok: false, reason: 'too_many' };
  if (!equalSecret(hash(code.replace(/\s/g, '')), row.code_hash)) {
    await db.query('update email_codes set attempts = attempts + 1 where email = $1', [email]);
    return { ok: false, reason: row.attempts + 1 >= maxAttempts ? 'too_many' : 'wrong' };
  }
  await db.query('delete from email_codes where email = $1', [email]);
  return { ok: true, email };
}
