// Rows as the app sends them (Room column names).
export const t0 = 1_765_000_000_000;

export const exercise = (id: string, name: string, kind: 'load' | 'time' = 'load', extra: Record<string, unknown> = {}) => ({
  id,
  legacy_id: null,
  name,
  group_name: 'peito',
  kind,
  time_unit: 'min',
  equipment: kind === 'time' ? 'other' : 'machine',
  counts_two_dumbbells: false,
  step_kg: null,
  plate_kg: null,
  aliases: [],
  notes: null,
  updated_at: t0,
  deleted: false,
  ...extra,
});

export const workout = (id: string, name: string, position: number) => ({ id, legacy_id: null, name, position, updated_at: t0, deleted: false });

export const item = (id: string, workoutId: string, exerciseId: string, position: number) => ({
  id,
  workout_id: workoutId,
  exercise_id: exerciseId,
  position,
  sets: 3,
  reps_min: 8,
  reps_max: 12,
  minutes_min: null,
  minutes_max: null,
  rest_sec: 90,
  notes: null,
  updated_at: t0,
  deleted: false,
});

export const session = (id: string, date: string, workoutId: string | null) => ({
  id,
  date,
  workout_id: workoutId,
  note: null,
  started_at: null,
  ended_at: null,
  updated_at: t0,
  deleted: false,
});

export const set = (id: string, sessionId: string, exerciseId: string, position: number, weight: number, reps = 10) => ({
  id,
  session_id: sessionId,
  exercise_id: exerciseId,
  position,
  weight_kg: weight,
  reps,
  logged_at: null,
  updated_at: t0,
  deleted: false,
});

// A plan of three workouts (Segunda, Quarta, Sexta), each with one exercise, and a run exercise.
export const plan = () => ({
  exercise: [exercise('ex-supino', 'Supino'), exercise('ex-remada', 'Remada'), exercise('ex-agacho', 'Agachamento'), exercise('ex-corrida', 'Corrida', 'time')],
  workout: [workout('w-seg', 'Segunda', 0), workout('w-qua', 'Quarta', 1), workout('w-sex', 'Sexta', 2)],
  workout_item: [item('i-seg', 'w-seg', 'ex-supino', 0), item('i-qua', 'w-qua', 'ex-remada', 0), item('i-sex', 'w-sex', 'ex-agacho', 0)],
});
