// Preloaded with `node --import ./dist/app-secrets.js`, before the entry point reads the
// environment. Cloud Run mounts one Secret Manager secret, a JSON object of env var name to value,
// as APP_SECRETS; one bundle with one version keeps Secret Manager in its free tier. A variable
// already set wins, so a local .env is never replaced by the bundle.

export const BUNDLE_VAR = 'APP_SECRETS';

export function spreadSecrets(env: NodeJS.ProcessEnv): string[] {
  const raw = env[BUNDLE_VAR];
  if (raw === undefined || raw.trim() === '') return [];
  let bundle: unknown;
  try {
    bundle = JSON.parse(raw);
  } catch {
    // The parser's message can quote the input, which is a secret.
    throw new Error(`${BUNDLE_VAR} is not valid JSON`);
  }
  if (typeof bundle !== 'object' || bundle === null || Array.isArray(bundle)) {
    throw new Error(`${BUNDLE_VAR} must be a JSON object of env var name to value`);
  }
  const applied: string[] = [];
  for (const [key, value] of Object.entries(bundle)) {
    if (typeof value !== 'string') throw new Error(`${BUNDLE_VAR}.${key} must be a string`);
    if (env[key] !== undefined) continue;
    env[key] = value;
    applied.push(key);
  }
  delete env[BUNDLE_VAR];
  return applied;
}

spreadSecrets(process.env);
