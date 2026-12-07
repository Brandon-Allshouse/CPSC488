// Small helpers for showing the daily goal and streak freezes.

/** A UTC date like "2026-12-05" as "Dec 5". The day is read in UTC, so it never shifts by a time zone. */
export function utcDayLabel(day: string): string {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(day)) return '';
  const date = new Date(`${day}T00:00:00Z`);
  if (Number.isNaN(date.getTime())) return '';
  return date.toLocaleDateString('en-US', { month: 'short', day: 'numeric', timeZone: 'UTC' });
}

/** The streak length that earns the next freeze: the next multiple of `every` above `streak`. */
export function nextFreezeAt(streak: number, every: number): number {
  return (Math.floor(Math.max(streak, 0) / every) + 1) * every;
}

/** How full the ring is, 0 to 1. Doing more than the goal still shows a full ring. */
export function goalFraction(done: number, goal: number): number {
  if (goal <= 0) return 0;
  return Math.min(Math.max(done, 0) / goal, 1);
}
