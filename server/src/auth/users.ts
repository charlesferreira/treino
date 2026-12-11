import type { Db } from '../db/pool.ts';
import type { User } from './tokens.ts';

export class NotAllowed extends Error {
  constructor(email: string) {
    super(`${email} is not on the list of who may use Treino`);
  }
}

export const normalizeEmail = (email: string) => email.trim().toLowerCase();

export async function isAllowed(db: Db, email: string): Promise<boolean> {
  const { rowCount } = await db.query('select 1 from allowed_emails where email = $1', [normalizeEmail(email)]);
  return rowCount === 1;
}

// The person behind a verified identity: the one it already points at, else the account with
// the same e-mail (Google and the code reach one account), else a new account, if allowed.
export async function userForIdentity(
  db: Db,
  identity: { provider: 'google' | 'email'; subject: string; email: string; name?: string | undefined },
): Promise<User> {
  const email = normalizeEmail(identity.email);
  const known = await db.query<User>(
    `select u.id, u.email, u.display_name as "displayName"
       from login_identities i join users u on u.id = i.user_id
      where i.provider = $1 and i.subject = $2`,
    [identity.provider, identity.subject],
  );
  if (known.rows[0]) return known.rows[0];
  if (!(await isAllowed(db, email))) throw new NotAllowed(email);
  const { rows } = await db.query<User>(
    `insert into users (email, display_name) values ($1, $2)
     on conflict (email) do update set display_name = coalesce(users.display_name, excluded.display_name)
     returning id, email, display_name as "displayName"`,
    [email, identity.name?.trim() || null],
  );
  const user = rows[0]!;
  await db.query(
    'insert into login_identities (provider, subject, user_id, email) values ($1, $2, $3, $4) on conflict do nothing',
    [identity.provider, identity.subject, user.id, email],
  );
  return user;
}

// The account and everything in it, at once: rows cascade from users. Play asks for this.
export async function deleteAccount(db: Db, userId: string): Promise<void> {
  const { rows } = await db.query<{ email: string }>('delete from users where id = $1 returning email', [userId]);
  if (rows[0]) await db.query('delete from email_codes where email = $1', [rows[0].email]);
}
