import { useEffect, useRef, useState } from 'react';
import { CircleAlert, Loader2 } from 'lucide-react';
import { isSessionExpired, messageFromServer } from '../api/client';
import { DAILY_GOALS, fetchGoal, setDailyGoal, type DailyGoalValue, type GoalStatus } from '../api/goal';
import { Alert } from '@/components/ui/alert';
import { Button } from '@/components/ui/button';
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card';
import { cn } from '@/lib/utils';

interface Props {
  /** The session ended some other way (401): show the login page. */
  onLogout: () => void;
}

// Shown before the server has answered, and if it ever leaves a choice out. Same as DailyGoal.java.
const NAMES: Record<DailyGoalValue, string> = { 3: 'Casual', 5: 'Regular', 10: 'Serious', 20: 'Intense' };

/**
 * Account page card: pick a daily goal (Casual 3, Regular 5, Serious 10 or Intense 20 learning
 * actions a day), saved as soon as it's clicked, with what counts and how streak freezes work.
 */
export default function DailyGoalCard({ onLogout }: Props) {
  // null until loaded
  const [status, setStatus] = useState<GoalStatus | null>(null);
  const [saving, setSaving] = useState(false);
  const [saved, setSaved] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const mounted = useRef(true);
  // Bumped by "Try again" after a failed load, which runs the load below again.
  const [loadTries, setLoadTries] = useState(0);

  useEffect(() => {
    mounted.current = true;
    setError(null);
    fetchGoal()
      .then((value) => mounted.current && setStatus(value))
      .catch((err) => mounted.current && fail(err, "Couldn't load your daily goal."));
    return () => void (mounted.current = false);
  }, [loadTries]);

  // A 401 means the session ended, so go to the login page; otherwise show the error.
  function fail(err: unknown, fallback: string) {
    if (isSessionExpired(err)) {
      onLogout();
      return;
    }
    setError(messageFromServer(err) ?? fallback);
  }

  // Saves right away and shows what the server saved, not what was clicked.
  async function choose(goal: DailyGoalValue) {
    if (saving || goal === status?.dailyGoal) return;
    setSaving(true);
    setSaved(false);
    setError(null);
    try {
      const value = await setDailyGoal(goal);
      if (!mounted.current) return;
      setStatus(value);
      setSaved(true);
    } catch (err) {
      if (mounted.current) fail(err, "Couldn't save your daily goal. Try again.");
    } finally {
      if (mounted.current) setSaving(false);
    }
  }

  const nameOf = (goal: DailyGoalValue) => status?.choices.find((c) => c.actions === goal)?.name ?? NAMES[goal];

  return (
    <Card>
      <CardHeader>
        <CardTitle id="daily-goal-title">Daily goal</CardTitle>
        <CardDescription>How many learning actions you aim for each day. Days end at midnight UTC.</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4">
        <fieldset className="flex flex-col gap-2" aria-labelledby="daily-goal-title">
          <div className="grid gap-2 sm:grid-cols-4">
            {DAILY_GOALS.map((goal) => {
              const checked = status?.dailyGoal === goal;
              return (
                <label
                  key={goal}
                  className={cn(
                    'flex cursor-pointer flex-col rounded-lg border px-3 py-2 text-sm transition-colors has-[:disabled]:cursor-default has-[:focus-visible]:ring-2 has-[:focus-visible]:ring-ring',
                    checked ? 'border-primary bg-primary-soft' : 'hover:bg-accent',
                  )}
                >
                  <input
                    type="radio"
                    name="daily-goal"
                    className="sr-only"
                    value={goal}
                    checked={checked}
                    disabled={status === null || saving}
                    onChange={() => void choose(goal)}
                  />
                  <span className="font-semibold">{nameOf(goal)}</span>
                  <span className="text-muted-foreground">{goal} a day</span>
                </label>
              );
            })}
          </div>
          {saving && (
            <p className="flex items-center gap-2 text-sm text-muted-foreground">
              <Loader2 aria-hidden="true" className="size-4 animate-spin" />
              Saving…
            </p>
          )}
        </fieldset>
        {saved && status && (
          <p className="text-sm text-muted-foreground" role="status">
            Saved. Your goal is {status.dailyGoal} a day ({status.doneToday} done today).
          </p>
        )}
        {error && (
          <Alert variant="destructive" role="alert">
            <CircleAlert aria-hidden="true" />
            <span>{error}</span>
            {status === null && (
              <Button variant="outline" size="sm" onClick={() => setLoadTries((n) => n + 1)}>
                Try again
              </Button>
            )}
          </Alert>
        )}
        <div className="flex flex-col gap-2 text-sm text-muted-foreground">
          <p>
            <span className="font-medium text-foreground">What counts:</span> each quiz question you get right on your first
            try, each missed question you get right on the Review tab or a Review card, each checkpoint question you get
            right, and each flashcard you review (Got it or Still learning). Wrong answers and watching videos don&apos;t
            count, and nothing counts twice.
          </p>
          <p>
            <span className="font-medium text-foreground">Streak freezes:</span> your streak is the days in a row you get
            at least one quiz question right on the first try. Every 7 days in a row earns a freeze, and you can hold 2. If
            you miss a day, a freeze is used for you and the streak keeps going.
          </p>
        </div>
      </CardContent>
    </Card>
  );
}
