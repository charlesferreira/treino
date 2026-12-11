export interface Config {
  port: number;
  // Where the service answers, without a trailing slash: the run.app URL in production.
  publicUrl: string;
  databaseUrl: string;
  // The audiences a Google ID token may carry: the web client (the one the Android app asks a
  // token for, and the one /login uses).
  google: { webClientId: string } | undefined;
  // undefined: codes are printed to the log instead of sent (local work only).
  resend: { apiKey: string; from: string } | undefined;
  connectorClientSecret: string | undefined;
}

const required = (env: NodeJS.ProcessEnv, name: string): string => {
  const value = env[name]?.trim();
  if (!value) throw new Error(`${name} is not set`);
  return value;
};

export function readConfig(env: NodeJS.ProcessEnv = process.env): Config {
  const production = env.NODE_ENV === 'production';
  const webClientId = env.GOOGLE_WEB_CLIENT_ID?.trim();
  const resendKey = env.RESEND_API_KEY?.trim();
  if (production && !resendKey) throw new Error('RESEND_API_KEY is not set: production must send the codes');
  return {
    port: Number(env.PORT ?? 8080),
    publicUrl: required(env, 'PUBLIC_URL').replace(/\/+$/, ''),
    databaseUrl: required(env, 'DATABASE_URL'),
    google: webClientId ? { webClientId } : undefined,
    resend: resendKey ? { apiKey: resendKey, from: env.MAIL_FROM?.trim() || 'Treino <treino@charlesferreira.dev>' } : undefined,
    connectorClientSecret: env.CONNECTOR_CLIENT_SECRET?.trim() || undefined,
  };
}
