import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { harness, post, type Harness } from './harness.ts';
import { exercise, plan, session, set, t0 } from './fixtures.ts';

let h: Harness;
beforeAll(async () => {
  h = await harness();
});
afterAll(() => h.drop());

const sync = async (token: string, body: unknown) => {
  const res = await h.app.request('/api/sync', post(body, token));
  return { status: res.status, body: (await res.json()) as any };
};

describe('sync', () => {
  it('pushes a plan and pulls it back from the start, parents first', async () => {
    const { token } = await h.signIn('a@example.com');
    const pushed = await sync(token, { since: 0, changes: plan() });
    expect(pushed.status).toBe(200);
    expect(pushed.body.accepted).toBe(10);
    const pulled = await sync(token, { since: 0 });
    expect(Object.keys(pulled.body.changes)).toEqual(['exercise', 'workout', 'workout_item']);
    expect(pulled.body.changes.exercise).toHaveLength(4);
    expect(pulled.body.changes.exercise[0]).toMatchObject({ id: 'ex-supino', aliases: [], deleted: false });
    const again = await sync(token, { since: pulled.body.cursor });
    expect(again.body.changes).toEqual({});
    expect(again.body.cursor).toBe(pulled.body.cursor);
  });

  it('keeps the later change of a row, and the older push comes back as stale', async () => {
    const { token } = await h.signIn('b@example.com');
    await sync(token, { changes: { exercise: [exercise('ex-1', 'Novo', 'load', { updated_at: t0 + 10 })] } });
    const older = await sync(token, { changes: { exercise: [exercise('ex-1', 'Velho', 'load', { updated_at: t0 + 5 })] } });
    expect(older.body).toMatchObject({ accepted: 0, stale: 1 });
    const { body } = await sync(token, { since: 0 });
    expect(body.changes.exercise[0].name).toBe('Novo');
  });

  it('keeps two people apart even with the same ids', async () => {
    const one = await h.signIn('c@example.com');
    const two = await h.signIn('d@example.com');
    await sync(one.token, { changes: { exercise: [exercise('ex-shared', 'De um')] } });
    await sync(two.token, { changes: { exercise: [exercise('ex-shared', 'De dois')] } });
    expect((await sync(one.token, { since: 0 })).body.changes.exercise.map((e: any) => e.name)).toEqual(['De um']);
    expect((await sync(two.token, { since: 0 })).body.changes.exercise.map((e: any) => e.name)).toEqual(['De dois']);
  });

  it('refuses a push whose child has no parent, and keeps nothing of it', async () => {
    const { token } = await h.signIn('e@example.com');
    const res = await sync(token, { changes: { exercise: [exercise('ex-x', 'X')], set_entry: [set('s-1', 'nope', 'ex-x', 0, 20)] } });
    expect(res.status).toBe(409);
    expect((await sync(token, { since: 0 })).body.changes).toEqual({});
  });

  it('pages a long pull and reaches the end', async () => {
    const { token } = await h.signIn('f@example.com');
    const rows = Array.from({ length: 30 }, (_, i) => exercise(`ex-${i}`, `E${i}`));
    await sync(token, { changes: { exercise: rows } });
    const { pull } = await import('../src/training/sync.ts');
    const { withUser } = await import('../src/db/pool.ts');
    const me = (await (await h.app.request('/api/me', { headers: { authorization: `Bearer ${token}` } })).json()) as any;
    let cursor = 0;
    const seen: string[] = [];
    for (let i = 0; i < 10; i++) {
      const page = await withUser(h.db.app, me.id, (db) => pull(db, cursor, 7));
      seen.push(...(page.changes.exercise ?? []).map((e) => e.id as string));
      cursor = page.cursor;
      if (!page.more) break;
    }
    expect(new Set(seen).size).toBe(30);
  });

  it('turns away a request without a phone token', async () => {
    expect((await h.app.request('/api/sync', post({}))).status).toBe(401);
  });

  it('moves a session to the tombstone the phone pulls', async () => {
    const { token } = await h.signIn('g@example.com');
    await sync(token, { changes: { ...plan(), workout_session: [session('s-1', '2026-12-08', 'w-seg')], set_entry: [set('set-1', 's-1', 'ex-supino', 0, 40)] } });
    const { cursor } = (await sync(token, { since: 0 })).body;
    await sync(token, { changes: { set_entry: [{ ...set('set-1', 's-1', 'ex-supino', 0, 40), deleted: true, updated_at: t0 + 1 }] } });
    const after = await sync(token, { since: cursor });
    expect(after.body.changes.set_entry).toEqual([expect.objectContaining({ id: 'set-1', deleted: true })]);
  });

  it('takes a tombstone with only the id, and keeps a later change over it', async () => {
    const { token } = await h.signIn('h@example.com');
    await sync(token, { changes: { ...plan(), workout_session: [session('s-1', '2026-12-08', 'w-seg')], set_entry: [set('set-1', 's-1', 'ex-supino', 0, 40), { ...set('set-2', 's-1', 'ex-supino', 1, 40), updated_at: t0 + 50 }] } });
    const { cursor } = (await sync(token, { since: 0 })).body;
    const res = await sync(token, {
      changes: {
        set_entry: [
          { id: 'set-1', updated_at: t0 + 10, deleted: true },
          { id: 'set-2', updated_at: t0 + 10, deleted: true },
          { id: 'never-seen', updated_at: t0 + 10, deleted: true },
        ],
      },
    });
    expect(res.status).toBe(200);
    expect(res.body).toMatchObject({ accepted: 2, stale: 1 });
    const after = await sync(token, { since: cursor });
    expect(after.body.changes.set_entry).toEqual([expect.objectContaining({ id: 'set-1', deleted: true, weight_kg: 40, updated_at: t0 + 10 })]);
  });

  it('refuses a bare row that is not a tombstone', async () => {
    const { token } = await h.signIn('i@example.com');
    expect((await sync(token, { changes: { set_entry: [{ id: 'x', updated_at: t0, deleted: false }] } })).status).toBe(400);
  });
});
