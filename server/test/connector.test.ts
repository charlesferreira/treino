import { createHash } from 'node:crypto';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { connectorSecret, harness, post, publicUrl, type Harness } from './harness.ts';
import { plan, session, set } from './fixtures.ts';

let h: Harness;
let phone: string;
let bearer: string;
beforeAll(async () => {
  h = await harness();
  phone = (await h.signIn('rui@example.com')).token;
  await h.app.request('/api/sync', post({ changes: { ...plan(), workout_session: [session('s-seg', '2026-12-07', 'w-seg')], set_entry: [set('x1', 's-seg', 'ex-supino', 0, 40)] } }, phone));
});
afterAll(() => h.drop());

const verifier = 'verifier-verifier-verifier-verifier-verifier-0001';
const challenge = createHash('sha256').update(verifier).digest('base64url');
const redirect = 'https://claude.ai/api/mcp/auth_callback';

// Signs in through the web page's code form and returns the cookie.
async function browserSignIn(email: string): Promise<string> {
  const form = (fields: Record<string, string>) => ({
    method: 'POST',
    headers: { 'content-type': 'application/x-www-form-urlencoded', 'sec-fetch-site': 'same-origin' },
    body: new URLSearchParams(fields).toString(),
  });
  await h.app.request('/login/email/start', form({ email, then: '/authorize' }));
  const code = h.mail.at(-1)!.code;
  const res = await h.app.request('/login/email/verify', form({ email, code, then: '/authorize' }));
  expect(res.status).toBe(303);
  return res.headers.get('set-cookie')!.split(';')[0]!;
}

describe('connector', () => {
  it('publishes its metadata', async () => {
    const res = await h.app.request('/.well-known/oauth-authorization-server');
    expect(await res.json()).toMatchObject({ authorization_endpoint: `${publicUrl}/authorize`, code_challenge_methods_supported: ['S256'] });
  });

  it('sends a signed-out person to the sign-in page and back', async () => {
    const query = new URLSearchParams({ client_id: 'treino', response_type: 'code', redirect_uri: redirect, code_challenge: challenge, code_challenge_method: 'S256', state: 'st' });
    const res = await h.app.request(`/authorize?${query}`);
    expect(res.status).toBe(302);
    expect(res.headers.get('location')).toMatch(/^\/login\?then=%2Fauthorize%3F/);
  });

  it('refuses a redirect outside Claude', async () => {
    const query = new URLSearchParams({ client_id: 'treino', response_type: 'code', redirect_uri: 'https://evil.example/cb', code_challenge: challenge, code_challenge_method: 'S256' });
    expect((await h.app.request(`/authorize?${query}`)).status).toBe(400);
  });

  it('runs the whole flow and opens the MCP', async () => {
    const cookie = await browserSignIn('rui@example.com');
    const fields = { client_id: 'treino', response_type: 'code', redirect_uri: redirect, code_challenge: challenge, code_challenge_method: 'S256', state: 'st' };
    const consent = await h.app.request(`/authorize?${new URLSearchParams(fields)}`, { headers: { cookie } });
    expect(await consent.text()).toContain('rui@example.com');
    const allowed = await h.app.request('/authorize', {
      method: 'POST',
      headers: { cookie, 'content-type': 'application/x-www-form-urlencoded', 'sec-fetch-site': 'same-origin' },
      body: new URLSearchParams({ ...fields, decision: 'allow' }).toString(),
    });
    const back = new URL(allowed.headers.get('location')!);
    expect(back.searchParams.get('state')).toBe('st');
    const token = await h.app.request('/token', {
      method: 'POST',
      headers: { 'content-type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({ grant_type: 'authorization_code', code: back.searchParams.get('code')!, code_verifier: verifier, redirect_uri: redirect, client_id: 'treino', client_secret: connectorSecret }).toString(),
    });
    expect(token.status).toBe(200);
    bearer = ((await token.json()) as any).access_token;
    expect((await h.app.request('/api/me', { headers: { authorization: `Bearer ${bearer}` } })).status).toBe(401);
  });

  it('answers 401 with the resource metadata without a token, and phone tokens do not open it', async () => {
    const res = await h.app.request('/mcp', post({ jsonrpc: '2.0', id: 1, method: 'tools/list' }));
    expect(res.status).toBe(401);
    expect(res.headers.get('www-authenticate')).toContain('resource_metadata=');
    expect((await h.app.request('/mcp', post({ jsonrpc: '2.0', id: 1, method: 'tools/list' }, phone))).status).toBe(401);
    expect((await h.app.request('/mcp', { method: 'GET' })).status).toBe(405);
  });

  const rpc = async (method: string, params: unknown = {}) => {
    const res = await h.app.request('/mcp', {
      method: 'POST',
      headers: { authorization: `Bearer ${bearer}`, 'content-type': 'application/json', accept: 'application/json, text/event-stream', 'mcp-protocol-version': '2025-06-18' },
      body: JSON.stringify({ jsonrpc: '2.0', id: 1, method, params }),
    });
    expect(res.status).toBe(200);
    return ((await res.json()) as any).result;
  };
  const call = async (name: string, args: Record<string, unknown> = {}) => {
    const result = await rpc('tools/call', { name, arguments: args });
    return { error: result.isError === true, value: result.isError ? result.content[0].text : JSON.parse(result.content[0].text) };
  };

  it('lists the tools with their hints', async () => {
    const { tools } = await rpc('tools/list');
    const names = tools.map((t: any) => t.name).sort();
    expect(names).toEqual([
      'choose_workout', 'create_exercise', 'create_workout', 'delete_session', 'delete_workout', 'get_exercise_progress', 'get_session',
      'get_training_status', 'list_sessions', 'list_workouts', 'log_session', 'rename_exercise', 'rename_workout', 'reorder_workouts',
      'replace_exercise', 'search_exercises', 'update_session', 'update_workout_items',
    ]);
    expect(tools.find((t: any) => t.name === 'delete_session').annotations).toMatchObject({ destructiveHint: true, readOnlyHint: false });
    expect(tools.find((t: any) => t.name === 'list_workouts').annotations).toMatchObject({ readOnlyHint: true });
  });

  it("follows the sequence: missed Monday, did Monday's on Wednesday, Friday is Wednesday's", async () => {
    // Segunda was logged on Monday 7 Dec; nothing since, so Friday 11 is still Quarta.
    let status = (await call('get_training_status', { today: '2026-12-11' })).value;
    expect(status.today_workout.name).toBe('Quarta');
    expect(status.week.days.map((d: any) => d.workout)).toEqual(['Segunda']);
    // The person moves Monday's day to Wednesday: the queue still says Quarta next.
    await call('update_session', { date: '2026-12-07', new_date: '2026-12-09', idempotency_key: 'k-move-0001' });
    status = (await call('get_training_status', { today: '2026-12-11' })).value;
    expect(status.today_workout.name).toBe('Quarta');
    expect(status.week.days[0].date).toBe('2026-12-09');
  });

  it("chooses today's workout and the phone pulls it", async () => {
    const before = ((await (await h.app.request('/api/sync', post({ since: 0 }, phone))).json()) as any).cursor;
    const chosen = await call('choose_workout', { date: '2026-12-11', workout_id: 'w-sex', idempotency_key: 'k-choose-001' });
    expect(chosen.value).toMatchObject({ workout: 'Sexta' });
    expect((await call('get_training_status', { today: '2026-12-11' })).value.today_workout.name).toBe('Sexta');
    const pulled = (await (await h.app.request('/api/sync', post({ since: before }, phone))).json()) as any;
    expect(pulled.changes.workout_session).toEqual([expect.objectContaining({ date: '2026-12-11', workout_id: 'w-sex' })]);
  });

  it('renames and reorders the workouts, once per key', async () => {
    await call('rename_workout', { workout_id: 'w-seg', name: 'Peito', idempotency_key: 'k-rename-01' });
    const order = await call('reorder_workouts', { workout_ids: ['w-sex', 'w-seg'], idempotency_key: 'k-order-001' });
    expect(order.value.map((w: any) => w.name)).toEqual(['Sexta', 'Peito', 'Quarta']);
    const again = await call('reorder_workouts', { workout_ids: ['w-qua'], idempotency_key: 'k-order-001' });
    expect(again.value.map((w: any) => w.name)).toEqual(['Sexta', 'Peito', 'Quarta']);
    expect((await call('rename_workout', { workout_id: 'w-seg', name: 'X', idempotency_key: 'k-order-001' })).error).toBe(true);
  });

  it('changes the exercises of a workout and keeps the history', async () => {
    const changed = await call('update_workout_items', {
      workout_id: 'w-seg',
      changes: [
        { op: 'replace_exercise', item_id: 'i-seg', exercise_id: 'ex-remada' },
        { op: 'add', exercise_id: 'ex-agacho', sets: 4, reps_min: 6, reps_max: 8, position: 1 },
        { op: 'update', item_id: 'i-seg', sets: 5 },
      ],
      idempotency_key: 'k-items-0001',
    });
    expect(changed.value.exercises.map((e: any) => [e.exercise, e.sets, e.reps])).toEqual([
      ['Agachamento', 4, '6-8'],
      ['Remada', 5, '8-12'],
    ]);
    const progress = await call('get_exercise_progress', { exercise_id: 'ex-supino' });
    expect(progress.value.max_kg).toBe(40);
  });

  it('creates a workout and logs a run outside the plan', async () => {
    const run = await call('search_exercises', { query: 'corr' });
    expect(run.value[0].exercise_id).toBe('ex-corrida');
    const created = await call('create_workout', { name: 'Pernas', exercises: [{ exercise_id: 'ex-agacho', sets: 3 }], idempotency_key: 'k-create-01' });
    expect(created.value).toMatchObject({ name: 'Pernas', position: 4 });
    const logged = await call('log_session', { date: '2026-12-10', times: [{ exercise_id: 'ex-corrida', minutes: 30, km: 5, place: 'Parque' }], idempotency_key: 'k-log-00001' });
    expect(logged.value.exercises[0]).toMatchObject({ exercise: 'Corrida', times: [expect.objectContaining({ minutes: 30, km: 5 })] });
    expect((await call('log_session', { date: '2026-12-10', sets: [{ exercise_id: 'ex-corrida', weight_kg: 1, reps: 1 }], idempotency_key: 'k-log-00002' })).error).toBe(true);
  });

  it('deletes a day as tombstones', async () => {
    const deleted = await call('delete_session', { date: '2026-12-10', idempotency_key: 'k-del-00001' });
    expect(deleted.value).toEqual({ date: '2026-12-10', deleted_entries: 1 });
    expect((await call('get_session', { date: '2026-12-10' })).error).toBe(true);
  });
});
