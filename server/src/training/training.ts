import { randomUUID } from 'node:crypto';
import type { Db } from '../db/pool.ts';
import { plusDays, suggestWorkout, upcoming } from './sequence.ts';
import { upsertRow } from './sync.ts';
import type { Row, TableName } from './tables.ts';

// What the MCP tools read and change. Every change is a row written with updated_at = now, so
// the next sync brings it to the phone. Deleting is a tombstone, never a row removed: the phone
// learns of it the same way.

export class TrainingError extends Error {}

export const zone = 'America/Sao_Paulo';
export const todayIn = (now = new Date()) => new Intl.DateTimeFormat('en-CA', { timeZone: zone }).format(now);

type Exercise = Row<'exercise'>;
type Workout = Row<'workout'>;
type Item = Row<'workout_item'>;
type Session = Row<'workout_session'>;
type SetEntry = Row<'set_entry'>;
type TimeEntry = Row<'time_entry'>;

const live = async <T extends TableName>(db: Db, table: T, where = '', params: unknown[] = []): Promise<Row<T>[]> => {
  const { rows } = await db.query(`select * from ${table} where not deleted ${where}`, params);
  return rows.map(({ user_id: _u, rev: _r, ...row }) => row) as Row<T>[];
};

const write = async <T extends TableName>(db: Db, userId: string, table: T, row: Row<T>): Promise<Row<T>> => {
  const stamped = { ...row, updated_at: Math.max(Date.now(), row.updated_at + 1) };
  await upsertRow(db, userId, table, stamped);
  return stamped;
};

interface Snapshot {
  exercises: Map<string, Exercise>;
  workouts: Workout[];
  items: Item[];
  sessions: Session[];
  sets: SetEntry[];
  times: TimeEntry[];
  executed: Set<string>;
}

async function snapshot(db: Db): Promise<Snapshot> {
  // One client runs one query at a time: in sequence, not Promise.all.
  const exercises = await live(db, 'exercise');
  const workouts = await live(db, 'workout', 'order by position');
  const items = await live(db, 'workout_item', 'order by workout_id, position');
  const sessions = await live(db, 'workout_session', 'order by date');
  const sets = await live(db, 'set_entry', 'order by session_id, exercise_id, position');
  const times = await live(db, 'time_entry', 'order by session_id, exercise_id, position');
  const executed = new Set<string>([...sets.map((s) => s.session_id), ...times.map((t) => t.session_id)]);
  return { exercises: new Map(exercises.map((e) => [e.id, e])), workouts, items, sessions, sets, times, executed };
}

const seq = (s: Session) => ({ id: s.id, date: s.date, workoutId: s.workout_id, startedAt: s.started_at });

const exerciseName = (snap: Snapshot, id: string) => snap.exercises.get(id)?.name ?? '(exercício apagado)';
const workoutName = (snap: Snapshot, id: string | null) => (id ? (snap.workouts.find((w) => w.id === id)?.name ?? '(treino apagado)') : null);

const volumeOf = (snap: Snapshot, sets: SetEntry[]) =>
  sets.reduce((sum, s) => sum + s.weight_kg * s.reps * (snap.exercises.get(s.exercise_id)?.counts_two_dumbbells ? 2 : 1), 0);

function durationMinutes(session: Session, sets: SetEntry[], times: TimeEntry[]): number | null {
  if (session.started_at && session.ended_at && session.ended_at > session.started_at) {
    return Math.round((session.ended_at - session.started_at) / 60_000);
  }
  const stamps = [...sets, ...times].map((e) => e.logged_at).filter((t): t is number => t !== null);
  if (stamps.length < 2) return null;
  return Math.round((Math.max(...stamps) - Math.min(...stamps)) / 60_000);
}

function daySummary(snap: Snapshot, session: Session) {
  const sets = snap.sets.filter((s) => s.session_id === session.id);
  const times = snap.times.filter((t) => t.session_id === session.id);
  return {
    session_id: session.id,
    date: session.date,
    workout_id: session.workout_id,
    workout: workoutName(snap, session.workout_id),
    sets: sets.length,
    times: times.length,
    volume_kg: Math.round(volumeOf(snap, sets)),
    duration_min: durationMinutes(session, sets, times),
    note: session.note,
  };
}

function workoutView(snap: Snapshot, workout: Workout) {
  return {
    workout_id: workout.id,
    name: workout.name,
    position: workout.position + 1,
    exercises: snap.items
      .filter((i) => i.workout_id === workout.id)
      .sort((a, b) => a.position - b.position)
      .map((i) => {
        const exercise = snap.exercises.get(i.exercise_id);
        return {
          item_id: i.id,
          exercise_id: i.exercise_id,
          exercise: exercise?.name ?? '(exercício apagado)',
          kind: exercise?.kind ?? 'load',
          sets: i.sets,
          reps: i.reps_min !== null ? (i.reps_max !== null && i.reps_max !== i.reps_min ? `${i.reps_min}-${i.reps_max}` : `${i.reps_min}`) : null,
          minutes: i.minutes_min !== null ? (i.minutes_max !== null && i.minutes_max !== i.minutes_min ? `${i.minutes_min}-${i.minutes_max}` : `${i.minutes_min}`) : null,
          rest_sec: i.rest_sec,
          notes: i.notes,
        };
      }),
  };
}

// Monday to Sunday of the week of [date].
export function weekOf(date: string): { from: string; to: string } {
  const day = new Date(`${date}T12:00:00Z`).getUTCDay();
  const from = plusDays(date, -((day + 6) % 7));
  return { from, to: plusDays(from, 6) };
}

/* ------------------------------------------------------------------ reads */

export async function trainingStatus(db: Db, today = todayIn()) {
  const snap = await snapshot(db);
  const sessions = snap.sessions.map(seq);
  const todays = suggestWorkout(snap.workouts, sessions, snap.executed, today);
  const next = upcoming(snap.workouts, sessions, snap.executed, today);
  const week = weekOf(today);
  const done = snap.sessions.filter((s) => snap.executed.has(s.id));
  const lastByWorkout = snap.workouts.map((w) => {
    const last = done.filter((s) => s.workout_id === w.id).at(-1);
    return { workout_id: w.id, name: w.name, position: w.position + 1, last_done: last?.date ?? null };
  });
  const todaySession = snap.sessions.find((s) => s.date === today);
  return {
    today,
    today_workout: todays ? { workout_id: todays.id, name: todays.name } : null,
    today_logged: todaySession ? daySummary(snap, todaySession) : null,
    next_to_do: next ? { workout_id: next.id, name: next.name } : null,
    week: { ...week, days: done.filter((s) => s.date >= week.from && s.date <= week.to).map((s) => daySummary(snap, s)) },
    sequence: lastByWorkout,
    recent: done.slice(-5).reverse().map((s) => daySummary(snap, s)),
  };
}

export async function listWorkouts(db: Db) {
  const snap = await snapshot(db);
  return snap.workouts.map((w) => workoutView(snap, w));
}

export async function listSessions(db: Db, from: string, to: string) {
  const snap = await snapshot(db);
  return snap.sessions.filter((s) => s.date >= from && s.date <= to && snap.executed.has(s.id)).map((s) => daySummary(snap, s));
}

export async function getSession(db: Db, date: string) {
  const snap = await snapshot(db);
  const sessions = snap.sessions.filter((s) => s.date === date);
  if (sessions.length === 0) throw new TrainingError(`nothing is logged on ${date}`);
  return sessions.map((session) => {
    const sets = snap.sets.filter((s) => s.session_id === session.id);
    const times = snap.times.filter((t) => t.session_id === session.id);
    const byExercise = new Map<string, { exercise_id: string; exercise: string; sets: unknown[]; times: unknown[] }>();
    const entry = (id: string) => {
      let e = byExercise.get(id);
      if (!e) byExercise.set(id, (e = { exercise_id: id, exercise: exerciseName(snap, id), sets: [], times: [] }));
      return e;
    };
    for (const s of sets) entry(s.exercise_id).sets.push({ set_id: s.id, weight_kg: s.weight_kg, reps: s.reps });
    for (const t of times) entry(t.exercise_id).times.push({ time_id: t.id, minutes: t.minutes, km: t.km, place: t.place });
    return { ...daySummary(snap, session), started_at: session.started_at, ended_at: session.ended_at, exercises: [...byExercise.values()] };
  });
}

export async function exerciseProgress(db: Db, exerciseId: string, limit = 12) {
  const snap = await snapshot(db);
  const exercise = snap.exercises.get(exerciseId);
  if (!exercise) throw new TrainingError(`no exercise ${exerciseId}: find it with search_exercises`);
  const byDate = new Map(snap.sessions.map((s) => [s.id, s.date]));
  const days = new Map<string, { date: string; max_kg: number; sets: number; volume_kg: number; minutes: number; km: number }>();
  const day = (date: string) => {
    let d = days.get(date);
    if (!d) days.set(date, (d = { date, max_kg: 0, sets: 0, volume_kg: 0, minutes: 0, km: 0 }));
    return d;
  };
  for (const s of snap.sets.filter((s) => s.exercise_id === exerciseId)) {
    const d = day(byDate.get(s.session_id) ?? '?');
    d.max_kg = Math.max(d.max_kg, s.weight_kg);
    d.sets++;
    d.volume_kg += s.weight_kg * s.reps * (exercise.counts_two_dumbbells ? 2 : 1);
  }
  for (const t of snap.times.filter((t) => t.exercise_id === exerciseId)) {
    const d = day(byDate.get(t.session_id) ?? '?');
    d.sets++;
    d.minutes += t.minutes;
    d.km += t.km ?? 0;
  }
  const ordered = [...days.values()].sort((a, b) => a.date.localeCompare(b.date));
  const best = ordered.reduce((m, d) => Math.max(m, d.max_kg), 0);
  return {
    exercise_id: exercise.id,
    name: exercise.name,
    kind: exercise.kind,
    equipment: exercise.equipment,
    weight_unit: exercise.counts_two_dumbbells ? 'kg por halter' : 'kg',
    max_kg: exercise.kind === 'load' ? best : null,
    days: ordered.slice(-limit).map((d) => ({ ...d, volume_kg: Math.round(d.volume_kg) })),
  };
}

export async function searchExercises(db: Db, query: string, limit = 20) {
  const needle = `%${query.trim().toLowerCase()}%`;
  const rows = await live(db, 'exercise', `and (lower(name) like $1 or lower(aliases::text) like $1) order by name limit $2`, [needle, limit]);
  return rows.map((e) => ({ exercise_id: e.id, name: e.name, group: e.group_name, kind: e.kind, equipment: e.equipment }));
}

/* ----------------------------------------------------------------- writes */

async function workoutById(db: Db, id: string): Promise<Workout> {
  const [w] = await live(db, 'workout', 'and id = $1', [id]);
  if (!w) throw new TrainingError(`no workout ${id}: list them with list_workouts`);
  return w;
}

async function exerciseById(db: Db, id: string): Promise<Exercise> {
  const [e] = await live(db, 'exercise', 'and id = $1', [id]);
  if (!e) throw new TrainingError(`no exercise ${id}: find it with search_exercises`);
  return e;
}

export async function renameWorkout(db: Db, userId: string, workoutId: string, name: string) {
  const w = await workoutById(db, workoutId);
  await write(db, userId, 'workout', { ...w, name: name.trim() });
  return { workout_id: w.id, name: name.trim() };
}

// The ids in their new order; any workout left out keeps its place after them.
export async function reorderWorkouts(db: Db, userId: string, orderedIds: string[]) {
  const workouts = await live(db, 'workout', 'order by position');
  const unknown = orderedIds.filter((id) => !workouts.some((w) => w.id === id));
  if (unknown.length) throw new TrainingError(`unknown workout ids: ${unknown.join(', ')}`);
  const known = [...new Set(orderedIds)];
  const order = [...known, ...workouts.map((w) => w.id).filter((id) => !known.includes(id))];
  for (const [position, id] of order.entries()) {
    const w = workouts.find((x) => x.id === id)!;
    if (w.position !== position) await write(db, userId, 'workout', { ...w, position });
  }
  return order.map((id, i) => ({ position: i + 1, workout_id: id, name: workouts.find((w) => w.id === id)!.name }));
}

async function sessionOfDate(db: Db, date: string): Promise<Session | undefined> {
  const [s] = await live(db, 'workout_session', 'and date = $1 order by started_at nulls first, id limit 1', [date]);
  return s;
}

const newSession = (date: string, workoutId: string | null): Session => ({
  id: randomUUID(),
  date,
  workout_id: workoutId,
  note: null,
  started_at: null,
  ended_at: null,
  updated_at: 0,
  deleted: false,
});

// "Today I do Wednesday's": the day's choice, as the app's own "Trocar treino" records it.
export async function chooseWorkout(db: Db, userId: string, date: string, workoutId: string) {
  const w = await workoutById(db, workoutId);
  const session = (await sessionOfDate(db, date)) ?? newSession(date, null);
  await write(db, userId, 'workout_session', { ...session, workout_id: w.id });
  return { date, workout_id: w.id, workout: w.name };
}

export async function updateSession(
  db: Db,
  userId: string,
  date: string,
  change: { new_date?: string | undefined; workout_id?: string | null | undefined; note?: string | null | undefined },
) {
  const session = await sessionOfDate(db, date);
  if (!session) throw new TrainingError(`nothing is logged on ${date}`);
  if (change.new_date && change.new_date !== date && (await sessionOfDate(db, change.new_date))) {
    throw new TrainingError(`${change.new_date} already has a day logged: move or delete that one first`);
  }
  if (change.workout_id) await workoutById(db, change.workout_id);
  const updated = await write(db, userId, 'workout_session', {
    ...session,
    date: change.new_date ?? session.date,
    workout_id: change.workout_id === undefined ? session.workout_id : change.workout_id,
    note: change.note === undefined ? session.note : change.note?.trim() || null,
  });
  return { session_id: updated.id, date: updated.date, workout_id: updated.workout_id, note: updated.note };
}

export async function deleteSession(db: Db, userId: string, date: string) {
  const sessions = await live(db, 'workout_session', 'and date = $1', [date]);
  if (sessions.length === 0) throw new TrainingError(`nothing is logged on ${date}`);
  let entries = 0;
  for (const s of sessions) {
    for (const e of await live(db, 'set_entry', 'and session_id = $1', [s.id])) {
      await write(db, userId, 'set_entry', { ...e, deleted: true });
      entries++;
    }
    for (const e of await live(db, 'time_entry', 'and session_id = $1', [s.id])) {
      await write(db, userId, 'time_entry', { ...e, deleted: true });
      entries++;
    }
    await write(db, userId, 'workout_session', { ...s, deleted: true });
  }
  return { date, deleted_entries: entries };
}

export interface ItemInput {
  exercise_id: string;
  sets: number;
  reps_min?: number | undefined;
  reps_max?: number | undefined;
  minutes_min?: number | undefined;
  minutes_max?: number | undefined;
  rest_sec?: number | undefined;
  notes?: string | undefined;
}

const itemRow = (workoutId: string, position: number, input: ItemInput, exercise: Exercise, id: string = randomUUID()): Item => ({
  id,
  workout_id: workoutId,
  exercise_id: exercise.id,
  position,
  sets: input.sets,
  reps_min: exercise.kind === 'load' ? (input.reps_min ?? 8) : null,
  reps_max: exercise.kind === 'load' ? (input.reps_max ?? input.reps_min ?? 12) : null,
  minutes_min: exercise.kind === 'time' ? (input.minutes_min ?? 10) : null,
  minutes_max: exercise.kind === 'time' ? (input.minutes_max ?? input.minutes_min ?? null) : null,
  rest_sec: input.rest_sec ?? (exercise.kind === 'load' ? 90 : 0),
  notes: input.notes?.trim() || null,
  updated_at: 0,
  deleted: false,
});

export async function createWorkout(db: Db, userId: string, name: string, items: ItemInput[]) {
  const workouts = await live(db, 'workout');
  const workout: Workout = {
    id: randomUUID(),
    legacy_id: null,
    name: name.trim(),
    position: workouts.reduce((m, w) => Math.max(m, w.position + 1), 0),
    updated_at: 0,
    deleted: false,
  };
  await write(db, userId, 'workout', workout);
  for (const [i, input] of items.entries()) {
    await write(db, userId, 'workout_item', itemRow(workout.id, i, input, await exerciseById(db, input.exercise_id)));
  }
  return (await listWorkouts(db)).find((w) => w.workout_id === workout.id)!;
}

export type ItemChange =
  | ({ op: 'add'; position?: number | undefined } & ItemInput)
  | { op: 'remove'; item_id: string }
  | ({ op: 'update'; item_id: string } & Partial<Omit<ItemInput, 'exercise_id'>>)
  | { op: 'replace_exercise'; item_id: string; exercise_id: string }
  | { op: 'move'; item_id: string; position: number };

// Changes to one workout's list, applied in order; positions are 1-based, as the user says them.
export async function updateWorkoutItems(db: Db, userId: string, workoutId: string, changes: ItemChange[]) {
  await workoutById(db, workoutId);
  let items = (await live(db, 'workout_item', 'and workout_id = $1 order by position', [workoutId])) as Item[];
  const find = (id: string) => {
    const item = items.find((i) => i.id === id);
    if (!item) throw new TrainingError(`no item ${id} in this workout: see get_workout`);
    return item;
  };
  const removed: Item[] = [];
  for (const change of changes) {
    if (change.op === 'add') {
      const row = itemRow(workoutId, 0, change, await exerciseById(db, change.exercise_id));
      const at = Math.min(Math.max((change.position ?? items.length + 1) - 1, 0), items.length);
      items.splice(at, 0, row);
    } else if (change.op === 'remove') {
      const item = find(change.item_id);
      items = items.filter((i) => i !== item);
      removed.push(item);
    } else if (change.op === 'update') {
      const item = find(change.item_id);
      const { op: _op, item_id: _id, ...fields } = change;
      Object.assign(item, Object.fromEntries(Object.entries(fields).filter(([, v]) => v !== undefined)));
      item.updated_at = -1;
    } else if (change.op === 'replace_exercise') {
      const item = find(change.item_id);
      const exercise = await exerciseById(db, change.exercise_id);
      Object.assign(item, itemRow(workoutId, item.position, { ...item, reps_min: item.reps_min ?? undefined, reps_max: item.reps_max ?? undefined, minutes_min: item.minutes_min ?? undefined, minutes_max: item.minutes_max ?? undefined, notes: item.notes ?? undefined, exercise_id: exercise.id }, exercise, item.id), { updated_at: -1 });
    } else {
      const item = find(change.item_id);
      items = items.filter((i) => i !== item);
      items.splice(Math.min(Math.max(change.position - 1, 0), items.length), 0, item);
    }
  }
  for (const [position, item] of items.entries()) {
    if (item.position !== position || item.updated_at <= 0) await write(db, userId, 'workout_item', { ...item, position, updated_at: Math.max(item.updated_at, 0) });
  }
  for (const item of removed) await write(db, userId, 'workout_item', { ...item, deleted: true });
  return (await listWorkouts(db)).find((w) => w.workout_id === workoutId)!;
}

export async function renameExercise(db: Db, userId: string, exerciseId: string, name: string) {
  const e = await exerciseById(db, exerciseId);
  await write(db, userId, 'exercise', { ...e, name: name.trim() });
  return { exercise_id: e.id, name: name.trim() };
}

export async function createExercise(
  db: Db,
  userId: string,
  input: { name: string; kind: 'load' | 'time'; equipment?: Exercise['equipment'] | undefined; time_unit?: 'min' | 's' | undefined },
) {
  const equipment = input.equipment ?? (input.kind === 'time' ? 'other' : 'machine');
  const exercise: Exercise = {
    id: randomUUID(),
    legacy_id: null,
    name: input.name.trim(),
    group_name: 'meus',
    kind: input.kind,
    time_unit: input.time_unit ?? 'min',
    equipment,
    counts_two_dumbbells: equipment === 'dumbbell',
    step_kg: null,
    plate_kg: null,
    aliases: [],
    notes: null,
    updated_at: 0,
    deleted: false,
  };
  await write(db, userId, 'exercise', exercise);
  return { exercise_id: exercise.id, name: exercise.name, kind: exercise.kind, equipment };
}

// One exercise for another in every workout that has it; the history keeps the old one.
export async function replaceExercise(db: Db, userId: string, fromId: string, toId: string, workoutId?: string) {
  await exerciseById(db, fromId);
  const to = await exerciseById(db, toId);
  const items = await live(db, 'workout_item', workoutId ? 'and exercise_id = $1 and workout_id = $2' : 'and exercise_id = $1', workoutId ? [fromId, workoutId] : [fromId]);
  if (items.length === 0) throw new TrainingError('no workout has that exercise');
  for (const item of items) await write(db, userId, 'workout_item', { ...item, exercise_id: to.id });
  return { replaced: items.length, exercise: to.name, workouts: [...new Set(items.map((i) => i.workout_id))] };
}

export async function deleteWorkout(db: Db, userId: string, workoutId: string) {
  const w = await workoutById(db, workoutId);
  for (const item of await live(db, 'workout_item', 'and workout_id = $1', [workoutId])) {
    await write(db, userId, 'workout_item', { ...item, deleted: true });
  }
  // The days it was done stay, without a workout, as in the app.
  for (const s of await live(db, 'workout_session', 'and workout_id = $1', [workoutId])) {
    await write(db, userId, 'workout_session', { ...s, workout_id: null });
  }
  await write(db, userId, 'workout', { ...w, deleted: true });
  const rest = await live(db, 'workout', 'order by position');
  for (const [position, x] of rest.entries()) if (x.position !== position) await write(db, userId, 'workout', { ...x, position });
  return { deleted: w.name };
}

export interface LogInput {
  date: string;
  workout_id?: string | undefined;
  note?: string | undefined;
  sets?: { exercise_id: string; weight_kg: number; reps: number }[] | undefined;
  times?: { exercise_id: string; minutes: number; km?: number | undefined; place?: string | undefined }[] | undefined;
}

// A workout logged after the fact, or one outside the plan (only a run). Entries are added to the
// day's session; positions follow the ones already there.
export async function logSession(db: Db, userId: string, input: LogInput) {
  if (!input.sets?.length && !input.times?.length) throw new TrainingError('give at least one set or one time');
  if (input.workout_id) await workoutById(db, input.workout_id);
  const existing = await sessionOfDate(db, input.date);
  const session = await write(db, userId, 'workout_session', {
    ...(existing ?? newSession(input.date, null)),
    workout_id: input.workout_id ?? existing?.workout_id ?? null,
    note: input.note?.trim() || existing?.note || null,
  });
  const next = new Map<string, number>();
  const position = async (table: 'set_entry' | 'time_entry', exerciseId: string) => {
    const key = `${table}:${exerciseId}`;
    if (!next.has(key)) {
      const rows = await live(db, table, 'and session_id = $1 and exercise_id = $2', [session.id, exerciseId]);
      next.set(key, rows.reduce((m, r) => Math.max(m, r.position + 1), 0));
    }
    const p = next.get(key)!;
    next.set(key, p + 1);
    return p;
  };
  for (const s of input.sets ?? []) {
    const e = await exerciseById(db, s.exercise_id);
    if (e.kind !== 'load') throw new TrainingError(`${e.name} is timed: log it in times`);
    await write(db, userId, 'set_entry', { id: randomUUID(), session_id: session.id, exercise_id: e.id, position: await position('set_entry', e.id), weight_kg: s.weight_kg, reps: s.reps, logged_at: null, updated_at: 0, deleted: false });
  }
  for (const t of input.times ?? []) {
    const e = await exerciseById(db, t.exercise_id);
    if (e.kind !== 'time') throw new TrainingError(`${e.name} is by load: log it in sets`);
    await write(db, userId, 'time_entry', { id: randomUUID(), session_id: session.id, exercise_id: e.id, position: await position('time_entry', e.id), minutes: t.minutes, km: t.km ?? null, place: t.place?.trim() || null, logged_at: null, updated_at: 0, deleted: false });
  }
  return (await getSession(db, input.date)).find((s) => s.session_id === session.id)!;
}
