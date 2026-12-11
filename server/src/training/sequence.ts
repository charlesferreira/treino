// The circular sequence, ported from android/domain/.../WorkoutSequence (Sequence.kt) so that
// Claude and the app name the same next workout. Order is workout.position. A session counts as
// done only with at least one set or time.

export interface SeqWorkout {
  id: string;
  position: number;
}

export interface SeqSession {
  id: string;
  date: string;
  workoutId: string | null;
  startedAt: number | null;
}

const later = (a: SeqSession, b: SeqSession) =>
  a.date !== b.date ? a.date > b.date : (a.startedAt ?? 0) !== (b.startedAt ?? 0) ? (a.startedAt ?? 0) > (b.startedAt ?? 0) : a.id > b.id;

export function lastExecuted(sessions: SeqSession[], executed: Set<string>, date: string): SeqSession | undefined {
  let best: SeqSession | undefined;
  for (const s of sessions) if (s.date < date && executed.has(s.id) && (!best || later(s, best))) best = s;
  return best;
}

export function nextInSequence<W extends SeqWorkout>(workouts: W[], sessions: SeqSession[], executed: Set<string>, date: string): W | undefined {
  const ordered = [...workouts].sort((a, b) => a.position - b.position);
  if (ordered.length === 0) return undefined;
  const anchor = lastExecuted(sessions, executed, date);
  if (!anchor) return ordered[0];
  const i = ordered.findIndex((w) => w.id === anchor.workoutId);
  if (i < 0) return ordered[0];
  return ordered[(i + 1) % ordered.length];
}

// The workout of a day: the one chosen or logged that day, else the next in the queue.
export function suggestWorkout<W extends SeqWorkout>(workouts: W[], sessions: SeqSession[], executed: Set<string>, date: string): W | undefined {
  let chosen: SeqSession | undefined;
  for (const s of sessions) {
    if (s.date !== date || s.workoutId === null) continue;
    if (!chosen || (s.startedAt ?? 0) > (chosen.startedAt ?? 0) || ((s.startedAt ?? 0) === (chosen.startedAt ?? 0) && s.id > chosen.id)) chosen = s;
  }
  const found = chosen && workouts.find((w) => w.id === chosen.workoutId);
  return found ?? nextInSequence(workouts, sessions, executed, date);
}

const plusDays = (date: string, days: number) => {
  const d = new Date(`${date}T12:00:00Z`);
  d.setUTCDate(d.getUTCDate() + days);
  return d.toISOString().slice(0, 10);
};

// What is still to do: today's workout until today has a record, then the one after it.
export function upcoming<W extends SeqWorkout>(workouts: W[], sessions: SeqSession[], executed: Set<string>, today: string): W | undefined {
  const doneToday = sessions.some((s) => s.date === today && executed.has(s.id));
  if (!doneToday) return suggestWorkout(workouts, sessions, executed, today);
  return nextInSequence(workouts, sessions, executed, plusDays(today, 1));
}

export { plusDays };
