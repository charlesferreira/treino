import pg from 'pg';

// bigint columns (rev, epoch milliseconds) fit a JS number for any date this app will see.
pg.types.setTypeParser(pg.types.builtins.INT8, (value) => Number(value));

export type Db = pg.PoolClient;

export function createPool(connectionString: string): pg.Pool {
  return new pg.Pool({ connectionString, max: 5, idleTimeoutMillis: 30_000 }).on('error', () => undefined);
}

async function inTransaction<T>(pool: pg.Pool, userId: string, work: (db: Db) => Promise<T>): Promise<T> {
  const client = await pool.connect();
  let broken: Error | undefined;
  try {
    await client.query('begin');
    // set_config(..., true) ends with the transaction: the next user of the connection starts clean.
    await client.query("select set_config('app.user_id', $1, true)", [userId]);
    const result = await work(client);
    await client.query('commit');
    return result;
  } catch (error) {
    await client.query('rollback').catch((failure: Error) => {
      broken = failure;
    });
    throw error;
  } finally {
    client.release(broken);
  }
}

// One transaction as this person: row security shows and accepts only their rows.
export const withUser = <T>(pool: pg.Pool, userId: string, work: (db: Db) => Promise<T>) => inTransaction(pool, userId, work);

// One transaction before anyone is known: the access tables only; the training tables read empty.
export const withSystem = <T>(pool: pg.Pool, work: (db: Db) => Promise<T>) => inTransaction(pool, '', work);

// Row security does not apply to a superuser, a role with BYPASSRLS or a table's owner; the
// server refuses to run as any of them.
export async function assertRowSecurity(pool: pg.Pool): Promise<void> {
  const { rows } = await pool.query<{ superuser: boolean; bypass: boolean; owns: boolean }>(`
    select r.rolsuper as superuser, r.rolbypassrls as bypass,
           exists (select from pg_class c join pg_namespace n on n.oid = c.relnamespace
                    where n.nspname = 'public' and c.relname = 'set_entry'
                      and pg_has_role(current_user, c.relowner, 'USAGE')) as owns
      from pg_roles r where r.rolname = current_user`);
  const row = rows[0];
  if (!row) throw new Error('the role of DATABASE_URL was not found');
  if (row.superuser || row.bypass || row.owns) {
    throw new Error('DATABASE_URL connects as a role that row security does not apply to: use the app role (README, "Banco")');
  }
}
