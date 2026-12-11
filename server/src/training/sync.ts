import { z } from 'zod';
import type { Db } from '../db/pool.ts';
import { columnsOf, rowSchemas, tableNames, toDb, type TableName } from './tables.ts';

// Sync with the app (README, "Sincronização"): the app pushes the rows it changed and pulls every
// row whose rev is above the cursor it holds. A row changed in two places keeps the change with
// the later updated_at; on a tie, the one that arrives last.

export const pushLimit = 1000;
export const pullLimit = 2000;

// A row the phone deleted no longer exists there, so its tombstone carries only the id and when.
// It marks the server's row deleted (if the server has one and its change is not later).
export const tombstone = z
  .object({ id: z.string().min(1).max(100), updated_at: z.number().int().nonnegative(), deleted: z.literal(true) })
  .strict()
  .transform((row) => ({ ...row, tombstoneOnly: true as const }));

const changeOf = <T extends TableName>(table: T) => z.union([tombstone, rowSchemas[table]]);
type Change<T extends TableName> = z.infer<ReturnType<typeof changeOf<T>>>;

export const syncRequest = z.object({
  since: z.number().int().nonnegative().default(0),
  changes: z
    .object(Object.fromEntries(tableNames.map((t) => [t, z.array(changeOf(t)).default([])])) as {
      [T in TableName]: z.ZodDefault<z.ZodArray<ReturnType<typeof changeOf<T>>>>;
    })
    .partial()
    .default({}),
});

export type SyncRequest = z.infer<typeof syncRequest>;

export interface SyncResponse {
  accepted: number;
  // Rows the server already had with a later change: the pull brings that version back.
  stale: number;
  cursor: number;
  more: boolean;
  changes: Partial<Record<TableName, Record<string, unknown>[]>>;
}

export async function upsertRow(db: Db, userId: string, table: TableName, row: Record<string, unknown>): Promise<boolean> {
  const columns = columnsOf(table);
  const values = columns.map((column) => toDb(table, column, row[column]));
  const placeholders = columns.map((_, i) => `$${i + 2}`);
  const updates = columns.filter((c) => c !== 'id').map((c) => `${c} = excluded.${c}`);
  const { rowCount } = await db.query(
    `insert into ${table} (user_id, ${columns.join(', ')}) values ($1, ${placeholders.join(', ')})
     on conflict (user_id, id) do update set ${updates.join(', ')}
     where ${table}.updated_at <= excluded.updated_at`,
    [userId, ...values],
  );
  return rowCount === 1;
}

// Accepted when the row is now a tombstone, or the server never had it (nothing to delete).
export async function deleteRow(db: Db, userId: string, table: TableName, id: string, updatedAt: number): Promise<boolean> {
  const { rows } = await db.query<{ applied: boolean }>(
    `with marked as (
       update ${table} set deleted = true, updated_at = $3
       where user_id = $1 and id = $2 and updated_at <= $3 returning 1
     )
     select exists (select 1 from marked) or not exists (select 1 from ${table} where user_id = $1 and id = $2) as applied`,
    [userId, id, updatedAt],
  );
  return rows[0]!.applied;
}

export async function push(db: Db, userId: string, changes: SyncRequest['changes']): Promise<{ accepted: number; stale: number }> {
  let accepted = 0;
  let stale = 0;
  for (const table of tableNames) {
    for (const row of (changes[table] ?? []) as Change<TableName>[]) {
      const applied =
        'tombstoneOnly' in row
          ? await deleteRow(db, userId, table, row.id, row.updated_at)
          : await upsertRow(db, userId, table, row as Record<string, unknown>);
      if (applied) accepted++;
      else stale++;
    }
  }
  return { accepted, stale };
}

export async function pull(db: Db, since: number, limit = pullLimit): Promise<Omit<SyncResponse, 'accepted' | 'stale'>> {
  const found: { table: TableName; rev: number; row: Record<string, unknown> }[] = [];
  let more = false;
  for (const table of tableNames) {
    const columns = columnsOf(table);
    const { rows } = await db.query<Record<string, unknown> & { rev: number }>(
      `select rev, ${columns.join(', ')} from ${table} where rev > $1 order by rev limit $2`,
      [since, limit + 1],
    );
    if (rows.length > limit) more = true;
    for (const { rev, ...row } of rows.slice(0, limit)) found.push({ table, rev, row });
  }
  found.sort((a, b) => a.rev - b.rev);
  if (found.length > limit) more = true;
  const page = found.slice(0, limit);
  const changes: SyncResponse['changes'] = {};
  for (const { table, row } of page) (changes[table] ??= []).push(row);
  return { cursor: page.at(-1)?.rev ?? since, more, changes };
}

export async function sync(db: Db, userId: string, request: SyncRequest): Promise<SyncResponse> {
  const total = tableNames.reduce((sum, t) => sum + (request.changes[t]?.length ?? 0), 0);
  if (total > pushLimit) throw new RangeError(`at most ${pushLimit} rows per push`);
  const pushed = await push(db, userId, request.changes);
  return { ...pushed, ...(await pull(db, request.since)) };
}
