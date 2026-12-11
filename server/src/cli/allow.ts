// npm run allow -- someone@example.com [--remove]: who may create an account.
import pg from 'pg';

const [email, flag] = process.argv.slice(2);
const url = process.env.DATABASE_OWNER_URL ?? process.env.DATABASE_URL;
if (!email || !url) {
  console.error('usage: npm run allow -- <email> [--remove]   (needs DATABASE_OWNER_URL or DATABASE_URL)');
  process.exit(2);
}
const client = new pg.Client({ connectionString: url });
await client.connect();
const address = email.trim().toLowerCase();
if (flag === '--remove') await client.query('delete from allowed_emails where email = $1', [address]);
else await client.query('insert into allowed_emails (email) values ($1) on conflict do nothing', [address]);
const { rows } = await client.query<{ email: string }>('select email from allowed_emails order by email');
console.log(rows.map((r) => r.email).join('\n'));
await client.end();
