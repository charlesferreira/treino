-- Treino server, first schema.
--
-- Two kinds of table:
-- - access (users, identities, codes, tokens): read and written only by the server code, before
--   anyone is known, so they carry no row security;
-- - training (exercise ... time_entry, idempotency): one person's data, with row security forced
--   on app.user_id, set per transaction by withUser (src/db/pool.ts).
--
-- The training tables mirror the Room tables of the Android app (android/app/.../data/Entities.kt)
-- column for column, plus user_id, rev, updated_at and deleted. The primary key is
-- (user_id, id): the catalog's ids are deterministic, so both phones hold the same ones.
-- Times the app writes stay epoch milliseconds (bigint), as in Room.

-- The role the server connects as is a member of treino_app (README, "Banco").
do $$ begin
  if not exists (select from pg_roles where rolname = 'treino_app') then
    create role treino_app nologin;
  end if;
end $$;

create table users (
  id uuid primary key default gen_random_uuid(),
  email text not null unique check (email = lower(email)),
  display_name text,
  -- The last change number given to this person's rows; see bump_rev.
  rev bigint not null default 0,
  created_at timestamptz not null default now()
);

-- Who may create an account (npm run allow). Signing in with an e-mail not here is refused.
create table allowed_emails (
  email text primary key check (email = lower(email)),
  added_at timestamptz not null default now()
);

-- A Google account is known by its subject, never by its e-mail, which can change hands.
create table login_identities (
  provider text not null check (provider in ('google', 'email')),
  subject text not null,
  user_id uuid not null references users on delete cascade,
  email text not null,
  created_at timestamptz not null default now(),
  primary key (provider, subject)
);
create index on login_identities (user_id);

-- The code of an e-mail sign-in: one live code per address, kept hashed.
create table email_codes (
  email text primary key,
  code_hash text not null,
  attempts int not null default 0,
  expires_at timestamptz not null
);

-- Every code sent, to limit sends per address and per IP.
create table email_sends (
  id bigint generated always as identity primary key,
  email text not null,
  ip text not null,
  sent_at timestamptz not null default now()
);
create index on email_sends (email, sent_at);
create index on email_sends (ip, sent_at);

-- Bearer tokens, kept hashed. client: 'android', 'web' (the sign-in cookie of /login) or the host
-- of a connector's redirect ('claude.ai').
create table api_tokens (
  token_hash text primary key,
  user_id uuid not null references users on delete cascade,
  client text not null,
  created_at timestamptz not null default now(),
  expires_at timestamptz not null,
  last_used_at timestamptz
);
create index on api_tokens (user_id, client);

create table connector_codes (
  code_hash text primary key,
  user_id uuid not null references users on delete cascade,
  code_challenge text not null,
  redirect_uri text not null,
  client_id text not null,
  expires_at timestamptz not null
);

-- Every row of one person gets the next number of that person's counter. The update takes the
-- user row's lock until the transaction ends, so the numbers commit in order and a pull from a
-- number never skips a row that commits later with a smaller one.
create function bump_rev() returns trigger language plpgsql as $$
begin
  update users set rev = rev + 1 where id = new.user_id returning rev into new.rev;
  if new.rev is null then
    raise exception 'unknown user %', new.user_id;
  end if;
  return new;
end $$;

create table exercise (
  user_id uuid not null references users on delete cascade,
  id text not null,
  legacy_id text,
  name text not null,
  group_name text not null,
  kind text not null check (kind in ('load', 'time')),
  time_unit text not null default 'min' check (time_unit in ('min', 's')),
  equipment text not null check (equipment in ('dumbbell', 'barbell', 'machine', 'cable', 'bodyweight', 'other')),
  counts_two_dumbbells boolean not null default false,
  step_kg double precision,
  plate_kg double precision,
  aliases jsonb not null default '[]',
  notes text,
  rev bigint not null default 0,
  updated_at bigint not null,
  deleted boolean not null default false,
  primary key (user_id, id)
);

create table workout (
  user_id uuid not null references users on delete cascade,
  id text not null,
  legacy_id text,
  name text not null,
  position int not null,
  rev bigint not null default 0,
  updated_at bigint not null,
  deleted boolean not null default false,
  primary key (user_id, id)
);

-- Foreign keys are checked at commit: a push may bring a child before its parent.
create table workout_item (
  user_id uuid not null references users on delete cascade,
  id text not null,
  workout_id text not null,
  exercise_id text not null,
  position int not null,
  sets int not null,
  reps_min int,
  reps_max int,
  minutes_min double precision,
  minutes_max double precision,
  rest_sec int not null,
  notes text,
  rev bigint not null default 0,
  updated_at bigint not null,
  deleted boolean not null default false,
  primary key (user_id, id),
  foreign key (user_id, workout_id) references workout (user_id, id) deferrable initially deferred,
  foreign key (user_id, exercise_id) references exercise (user_id, id) deferrable initially deferred
);

-- "session" in the app; workout_session here, so it never reads as a sign-in session.
create table workout_session (
  user_id uuid not null references users on delete cascade,
  id text not null,
  date text not null check (date ~ '^\d{4}-\d{2}-\d{2}$'),
  workout_id text,
  note text,
  started_at bigint,
  ended_at bigint,
  rev bigint not null default 0,
  updated_at bigint not null,
  deleted boolean not null default false,
  primary key (user_id, id),
  foreign key (user_id, workout_id) references workout (user_id, id) deferrable initially deferred
);
create index on workout_session (user_id, date);

create table set_entry (
  user_id uuid not null references users on delete cascade,
  id text not null,
  session_id text not null,
  exercise_id text not null,
  position int not null,
  weight_kg double precision not null,
  reps int not null,
  logged_at bigint,
  rev bigint not null default 0,
  updated_at bigint not null,
  deleted boolean not null default false,
  primary key (user_id, id),
  foreign key (user_id, session_id) references workout_session (user_id, id) deferrable initially deferred,
  foreign key (user_id, exercise_id) references exercise (user_id, id) deferrable initially deferred
);
create index on set_entry (user_id, session_id);
create index on set_entry (user_id, exercise_id);

create table time_entry (
  user_id uuid not null references users on delete cascade,
  id text not null,
  session_id text not null,
  exercise_id text not null,
  position int not null,
  minutes double precision not null,
  km double precision,
  place text,
  logged_at bigint,
  rev bigint not null default 0,
  updated_at bigint not null,
  deleted boolean not null default false,
  primary key (user_id, id),
  foreign key (user_id, session_id) references workout_session (user_id, id) deferrable initially deferred,
  foreign key (user_id, exercise_id) references exercise (user_id, id) deferrable initially deferred
);
create index on time_entry (user_id, session_id);

-- What a tool call with an idempotency_key answered, so a retry answers the same and acts once.
create table idempotency (
  user_id uuid not null references users on delete cascade,
  key text not null,
  tool text not null,
  result jsonb not null,
  created_at timestamptz not null default now(),
  primary key (user_id, key)
);

do $$
declare t text;
begin
  foreach t in array array['exercise', 'workout', 'workout_item', 'workout_session', 'set_entry', 'time_entry'] loop
    execute format('create index on %I (user_id, rev)', t);
    execute format('create trigger %I before insert or update on %I for each row execute function bump_rev()', t || '_rev', t);
  end loop;
  foreach t in array array['exercise', 'workout', 'workout_item', 'workout_session', 'set_entry', 'time_entry', 'idempotency'] loop
    execute format('alter table %I enable row level security', t);
    execute format('alter table %I force row level security', t);
    execute format(
      'create policy own_rows on %I using (user_id = nullif(current_setting(''app.user_id'', true), '''')::uuid)'
      ' with check (user_id = nullif(current_setting(''app.user_id'', true), '''')::uuid)', t);
    execute format('grant select, insert, update, delete on %I to treino_app', t);
  end loop;
end $$;

grant select, insert, update, delete on users, allowed_emails, login_identities, email_codes, api_tokens, connector_codes to treino_app;
grant select, insert, delete on email_sends to treino_app;
grant usage on all sequences in schema public to treino_app;
