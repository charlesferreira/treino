import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { harness, post, type Harness } from './harness.ts';

let h: Harness;
beforeAll(async () => {
  h = await harness();
});
afterAll(() => h.drop());

const json = async (res: Response) => ({ status: res.status, body: (await res.json()) as any });

describe('e-mail code', () => {
  it('signs in an allowed address with the code it was sent', async () => {
    await h.allow('ana@example.com');
    expect((await json(await h.app.request('/auth/email/start', post({ email: ' Ana@Example.com ' })))).body).toEqual({ sent: true });
    const code = h.mail.at(-1)!;
    expect(code.to).toBe('ana@example.com');
    const res = await json(await h.app.request('/auth/email/verify', post({ email: 'ana@example.com', code: code.code })));
    expect(res.status).toBe(200);
    expect(res.body.user.email).toBe('ana@example.com');
    const me = await json(await h.app.request('/api/me', { headers: { authorization: `Bearer ${res.body.token}` } }));
    expect(me.body.email).toBe('ana@example.com');
  });

  it('sends nothing to an address off the list', async () => {
    const before = h.mail.length;
    const res = await json(await h.app.request('/auth/email/start', post({ email: 'stranger@example.com' })));
    expect(res).toEqual({ status: 403, body: { error: 'not_allowed' } });
    expect(h.mail.length).toBe(before);
  });

  it('spends the code after five wrong tries', async () => {
    await h.allow('bia@example.com');
    await h.app.request('/auth/email/start', post({ email: 'bia@example.com' }));
    const code = h.mail.at(-1)!.code;
    const wrong = code === '000000' ? '111111' : '000000';
    for (let i = 0; i < 4; i++) expect((await h.app.request('/auth/email/verify', post({ email: 'bia@example.com', code: wrong }))).status).toBe(401);
    expect((await h.app.request('/auth/email/verify', post({ email: 'bia@example.com', code: wrong }))).status).toBe(410);
    expect((await h.app.request('/auth/email/verify', post({ email: 'bia@example.com', code }))).status).toBe(410);
  });

  it('limits sends to five an hour per address', async () => {
    await h.allow('cai@example.com');
    const statuses: number[] = [];
    for (let i = 0; i < 6; i++) statuses.push((await h.app.request('/auth/email/start', post({ email: 'cai@example.com' }))).status);
    expect(statuses).toEqual([200, 200, 200, 200, 200, 429]);
  });
});

describe('Google', () => {
  it('reaches the same account as the e-mail code', async () => {
    const byCode = await h.signIn('dan@example.com');
    h.google.set('google-token', { subject: 'g-123', email: 'Dan@example.com', name: 'Dan' });
    const res = await json(await h.app.request('/auth/google', post({ id_token: 'google-token' })));
    expect(res.status).toBe(200);
    expect(res.body.user.id).toBe(byCode.userId);
  });

  it('refuses an account off the list and a bad token', async () => {
    h.google.set('other', { subject: 'g-9', email: 'nope@example.com', name: undefined });
    expect((await h.app.request('/auth/google', post({ id_token: 'other' }))).status).toBe(403);
    expect((await h.app.request('/auth/google', post({ id_token: 'forged' }))).status).toBe(401);
  });
});

describe('account', () => {
  it('signs out and deletes everything', async () => {
    const { token, userId } = await h.signIn('eva@example.com');
    const auth = { authorization: `Bearer ${token}` };
    expect((await h.app.request('/api/me', { method: 'DELETE', headers: auth })).status).toBe(204);
    expect((await h.app.request('/api/me', { headers: auth })).status).toBe(401);
    const { rowCount } = await h.db.owner.query('select 1 from users where id = $1', [userId]);
    expect(rowCount).toBe(0);
  });
});
