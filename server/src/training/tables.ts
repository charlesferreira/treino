import { z } from 'zod';

// The six synced tables. Field names are the Room column names (android/.../data/Entities.kt),
// so the app sends and reads its own rows as they are. Every row also carries updated_at (epoch
// milliseconds of its last change, where it was made) and deleted (a tombstone).

const id = z.string().min(1).max(100);
const text = (max: number) => z.string().max(max);
const optionalText = (max: number) => z.string().max(max).nullable().default(null);
const millis = z.number().int().nonnegative().nullable().default(null);
const count = z.number().int().min(0).max(100_000);

const base = { id, updated_at: z.number().int().nonnegative(), deleted: z.boolean().default(false) };

export const rowSchemas = {
  exercise: z.object({
    ...base,
    legacy_id: optionalText(100),
    name: text(200),
    group_name: text(100),
    kind: z.enum(['load', 'time']),
    time_unit: z.enum(['min', 's']).default('min'),
    equipment: z.enum(['dumbbell', 'barbell', 'machine', 'cable', 'bodyweight', 'other']),
    counts_two_dumbbells: z.boolean().default(false),
    step_kg: z.number().nonnegative().nullable().default(null),
    plate_kg: z.number().nonnegative().nullable().default(null),
    aliases: z.array(text(200)).max(50).default([]),
    notes: optionalText(2000),
  }),
  workout: z.object({
    ...base,
    legacy_id: optionalText(100),
    name: text(200),
    position: count,
  }),
  workout_item: z.object({
    ...base,
    workout_id: id,
    exercise_id: id,
    position: count,
    sets: count,
    reps_min: count.nullable().default(null),
    reps_max: count.nullable().default(null),
    minutes_min: z.number().nonnegative().nullable().default(null),
    minutes_max: z.number().nonnegative().nullable().default(null),
    rest_sec: count,
    notes: optionalText(2000),
  }),
  workout_session: z.object({
    ...base,
    date: z.string().regex(/^\d{4}-\d{2}-\d{2}$/),
    workout_id: id.nullable().default(null),
    note: optionalText(4000),
    started_at: millis,
    ended_at: millis,
  }),
  set_entry: z.object({
    ...base,
    session_id: id,
    exercise_id: id,
    position: count,
    weight_kg: z.number().min(0).max(2000),
    reps: count,
    logged_at: millis,
  }),
  time_entry: z.object({
    ...base,
    session_id: id,
    exercise_id: id,
    position: count,
    minutes: z.number().min(0).max(100_000),
    km: z.number().min(0).max(100_000).nullable().default(null),
    place: optionalText(200),
    logged_at: millis,
  }),
};

export type TableName = keyof typeof rowSchemas;
export type Row<T extends TableName> = z.infer<(typeof rowSchemas)[T]>;

// Parents first: a pull applied in this order never meets a child before its parent.
export const tableNames: TableName[] = ['exercise', 'workout', 'workout_item', 'workout_session', 'set_entry', 'time_entry'];

// Every column a row carries, in a fixed order, from the schema itself.
export const columnsOf = (table: TableName): string[] => Object.keys(rowSchemas[table].shape);

// jsonb columns go to the driver as JSON text.
export const toDb = (table: TableName, column: string, value: unknown): unknown =>
  table === 'exercise' && column === 'aliases' ? JSON.stringify(value) : value;
