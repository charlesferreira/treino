import { randomBytes } from 'node:crypto';
import pg from 'pg';
import { migrate } from '../src/db/migrate.ts';
import { createPool } from '../src/db/pool.ts';

// TEST_DATABASE_URL: a local Postgres role that can create databases and roles.
const server = () => new URL(process.env.TEST_DATABASE_URL ?? 'postgres://localhost:5432/postgres');

export interface TestDatabase {
  owner: pg.Pool;
  app: pg.Pool;
  drop(): Promise<void>;
}

export async function createDatabase(): Promise<TestDatabase> {
  const suffix = randomBytes(5).toString('hex');
  const name = `treino_test_${suffix}`;
  const login = `treino_test_app_${suffix}`;
  const admin = new pg.Client({ connectionString: server().href });
  await admin.connect();
  await admin.query(`create database ${name}`);
  const at = (user?: string) => {
    const url = new URL(server().href);
    url.pathname = `/${name}`;
    if (user) {
      url.username = user;
      url.password = '';
    }
    return url.href;
  };
  await migrate(at());
  // As in Neon: a login role that is only a member of treino_app.
  await admin.query(`create role ${login} login in role treino_app`);
  const owner = createPool(at());
  const app = createPool(at(login));
  return {
    owner,
    app,
    async drop() {
      await app.end();
      await owner.end();
      await admin.query(`drop database ${name} with (force)`);
      await admin.query(`drop role ${login}`);
      await admin.end();
    },
  };
}
