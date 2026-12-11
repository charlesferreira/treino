import { Hono, type Context } from 'hono';
import { deleteCookie, getCookie, setCookie } from 'hono/cookie';
import type pg from 'pg';
import { startEmailCode, verifyEmailCode } from '../auth/email-code.ts';
import type { VerifyGoogle } from '../auth/google.ts';
import type { Mailer } from '../auth/mailer.ts';
import { equalSecret, issueToken, revokeToken, tokenDays, userByToken, type User } from '../auth/tokens.ts';
import { deleteAccount, NotAllowed, userForIdentity } from '../auth/users.ts';
import { withSystem } from '../db/pool.ts';

// The browser pages: sign-in (for the Claude connector) and deleting the account (the link Play
// asks for). A signed-in browser holds a 'web' token in a cookie.

export const sessionCookie = 'treino_session';

export const escapeHtml = (value: string) =>
  value.replace(/[&<>"']/g, (ch) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[ch]!);

export function page(title: string, body: string, head = ''): string {
  return `<!doctype html>
<html lang="pt-BR">
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>${escapeHtml(title)}</title>
<style>
  :root { color-scheme: dark; }
  body { font: 16px/1.5 system-ui, sans-serif; background: #101113; color: #f2efe9; max-width: 26rem; margin: 10vh auto; padding: 0 1.5rem; }
  h1 { font-size: 1.4rem; margin-bottom: .25rem; }
  p.muted { color: #a8a49d; }
  input { width: 100%; box-sizing: border-box; padding: .7rem; font: inherit; border-radius: 10px; border: 1px solid #2a2d33; background: #1a1c20; color: inherit; }
  button { margin-top: .75rem; padding: .7rem 1.2rem; font: inherit; font-weight: 600; border-radius: 999px; border: 0; background: #ff7a45; color: #1a0d06; cursor: pointer; }
  button.secondary { background: #1a1c20; color: #f2efe9; border: 1px solid #2a2d33; }
  .or { margin: 1.5rem 0 1rem; color: #8a867f; }
  .error { color: #ff8a80; }
</style>
${head}
<body>
${body}
</body>
</html>`;
}

// Only this service's own paths: a then= pointing elsewhere would send a signed-in person away.
export const safeThen = (value: string | undefined) => (value && /^\/(authorize|account\/delete)(\?|$)/.test(value) ? value : '/account');

export function signedInUser(pool: pg.Pool, c: Context): Promise<User | undefined> {
  const token = getCookie(c, sessionCookie);
  return token ? withSystem(pool, (db) => userByToken(db, token, (client) => client === 'web')) : Promise.resolve(undefined);
}

export interface WebOptions {
  pool: pg.Pool;
  publicUrl: string;
  mailer: Mailer;
  verifyGoogle: VerifyGoogle | undefined;
  googleWebClientId: string | undefined;
}

const clientIp = (c: Context) => c.req.header('x-forwarded-for')?.split(',')[0]?.trim() || 'unknown';

export function web({ pool, publicUrl, mailer, verifyGoogle, googleWebClientId }: WebOptions): Hono {
  const app = new Hono();
  const secure = publicUrl.startsWith('https://');
  const origin = new URL(publicUrl).origin;

  // A form of another site posting here would act for whoever is signed in.
  const sameSite = (c: Context) => {
    const site = c.req.header('sec-fetch-site');
    return site === 'same-origin' || (site === undefined && c.req.header('origin') === origin);
  };

  const startSession = async (c: Context, user: User, then: string) => {
    const { token } = await withSystem(pool, (db) => issueToken(db, user.id, 'web', tokenDays.web));
    setCookie(c, sessionCookie, token, { httpOnly: true, secure, sameSite: 'Lax', path: '/', maxAge: tokenDays.web * 86_400 });
    return c.redirect(safeThen(then), 303);
  };

  const loginPage = (then: string, options: { email?: string; step?: 'code'; error?: string } = {}) => {
    const hidden = `<input type="hidden" name="then" value="${escapeHtml(then)}">`;
    const error = options.error ? `<p class="error">${escapeHtml(options.error)}</p>` : '';
    if (options.step === 'code') {
      return page(
        'Entrar no Treino',
        `<h1>Confira seu e-mail</h1>
<p class="muted">Enviamos um código de 6 dígitos para ${escapeHtml(options.email ?? '')}.</p>
${error}
<form method="post" action="/login/email/verify">
  ${hidden}<input type="hidden" name="email" value="${escapeHtml(options.email ?? '')}">
  <input name="code" inputmode="numeric" autocomplete="one-time-code" maxlength="6" placeholder="Código" required autofocus>
  <button type="submit">Entrar</button>
</form>`,
      );
    }
    const google = googleWebClientId
      ? `<div id="g_id_onload" data-client_id="${escapeHtml(googleWebClientId)}" data-ux_mode="redirect"
      data-login_uri="${escapeHtml(`${publicUrl}/login/google?then=${encodeURIComponent(then)}`)}" data-auto_prompt="false"></div>
<div class="g_id_signin" data-type="standard" data-theme="filled_black" data-shape="pill" data-text="continue_with" data-locale="pt-BR"></div>
<p class="or">ou entre com um código no e-mail</p>`
      : '';
    return page(
      'Entrar no Treino',
      `<h1>Entrar no Treino</h1>
${error}
${google}
<form method="post" action="/login/email/start">
  ${hidden}
  <input name="email" type="email" autocomplete="email" placeholder="seu@email.com" value="${escapeHtml(options.email ?? '')}" required>
  <button type="submit">Receber código</button>
</form>`,
      googleWebClientId ? '<script src="https://accounts.google.com/gsi/client" async></script>' : '',
    );
  };

  app.get('/login', (c) => c.html(loginPage(safeThen(c.req.query('then')))));

  // Google posts the ID token here (ux_mode redirect), with the double-submit CSRF cookie.
  app.post('/login/google', async (c) => {
    const then = safeThen(c.req.query('then'));
    const form = await c.req.parseBody();
    const credential = typeof form.credential === 'string' ? form.credential : '';
    const csrf = typeof form.g_csrf_token === 'string' ? form.g_csrf_token : '';
    if (!verifyGoogle || !csrf || !equalSecret(csrf, getCookie(c, 'g_csrf_token') ?? '')) {
      return c.html(loginPage(then, { error: 'Não foi possível entrar com o Google. Tente de novo.' }), 400);
    }
    const identity = await verifyGoogle(credential);
    if (!identity) return c.html(loginPage(then, { error: 'Não foi possível entrar com o Google. Tente de novo.' }), 401);
    try {
      const user = await withSystem(pool, (db) => userForIdentity(db, { provider: 'google', ...identity }));
      return startSession(c, user, then);
    } catch (error) {
      if (error instanceof NotAllowed) return c.html(loginPage(then, { error: `${identity.email} não tem acesso ao Treino.` }), 403);
      throw error;
    }
  });

  app.post('/login/email/start', async (c) => {
    if (!sameSite(c)) return c.text('forbidden', 403);
    const form = await c.req.parseBody();
    const then = safeThen(typeof form.then === 'string' ? form.then : undefined);
    const email = typeof form.email === 'string' ? form.email : '';
    const result = await withSystem(pool, (db) => startEmailCode(db, mailer, email, clientIp(c)));
    if (result.sent) return c.html(loginPage(then, { email, step: 'code' }));
    const message = { invalid: 'Confira o e-mail digitado.', not_allowed: `${email} não tem acesso ao Treino.`, too_many: 'Muitos códigos pedidos. Tente de novo em uma hora.' }[result.reason];
    return c.html(loginPage(then, { email, error: message }), result.reason === 'too_many' ? 429 : 400);
  });

  app.post('/login/email/verify', async (c) => {
    if (!sameSite(c)) return c.text('forbidden', 403);
    const form = await c.req.parseBody();
    const then = safeThen(typeof form.then === 'string' ? form.then : undefined);
    const email = typeof form.email === 'string' ? form.email : '';
    const result = await withSystem(pool, (db) => verifyEmailCode(db, email, typeof form.code === 'string' ? form.code : ''));
    if (!result.ok) {
      if (result.reason === 'wrong') return c.html(loginPage(then, { email, step: 'code', error: 'Código errado.' }), 401);
      return c.html(loginPage(then, { email, error: 'O código expirou. Peça outro.' }), 410);
    }
    try {
      const user = await withSystem(pool, (db) => userForIdentity(db, { provider: 'email', subject: result.email, email: result.email }));
      return startSession(c, user, then);
    } catch (error) {
      if (error instanceof NotAllowed) return c.html(loginPage(then, { error: `${email} não tem acesso ao Treino.` }), 403);
      throw error;
    }
  });

  app.get('/account', async (c) => {
    const user = await signedInUser(pool, c);
    if (!user) return c.redirect('/login', 302);
    return c.html(
      page(
        'Treino',
        `<h1>Treino</h1>
<p class="muted">Conectado como ${escapeHtml(user.email)}.</p>
<form method="post" action="/logout"><button class="secondary" type="submit">Sair</button></form>`,
      ),
    );
  });

  app.post('/logout', async (c) => {
    if (!sameSite(c)) return c.text('forbidden', 403);
    const token = getCookie(c, sessionCookie);
    if (token) await withSystem(pool, (db) => revokeToken(db, token));
    deleteCookie(c, sessionCookie, { path: '/' });
    return c.redirect('/login', 303);
  });

  app.get('/account/delete', async (c) => {
    const user = await signedInUser(pool, c);
    if (!user) return c.redirect(`/login?then=${encodeURIComponent('/account/delete')}`, 302);
    return c.html(
      page(
        'Apagar conta',
        `<h1>Apagar conta</h1>
<p>A conta ${escapeHtml(user.email)} e todos os treinos salvos no servidor serão apagados. Não pode ser desfeito.</p>
<p class="muted">O que está no celular continua lá até você desinstalar o app.</p>
<form method="post" action="/account/delete"><button type="submit">Apagar conta</button></form>`,
      ),
    );
  });

  app.post('/account/delete', async (c) => {
    if (!sameSite(c)) return c.text('forbidden', 403);
    const user = await signedInUser(pool, c);
    if (!user) return c.redirect('/login', 303);
    await withSystem(pool, (db) => deleteAccount(db, user.id));
    deleteCookie(c, sessionCookie, { path: '/' });
    return c.html(page('Conta apagada', '<h1>Conta apagada</h1><p>Seus dados foram apagados do servidor.</p>'));
  });

  return app;
}
