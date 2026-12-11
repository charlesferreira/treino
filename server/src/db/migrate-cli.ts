// npm run db:migrate: applies db/migrations as the owner (DATABASE_OWNER_URL, Neon's direct URL).
import { migrate } from './migrate.ts';

const url = process.env.DATABASE_OWNER_URL;
if (!url) {
  console.error('DATABASE_OWNER_URL is not set: the owner role, direct (not pooled) URL');
  process.exit(2);
}
const applied = await migrate(url);
console.log(applied.length ? `applied: ${applied.join(', ')}` : 'nothing to apply');
