import { useEffect, useState } from 'react';
import { Flame, Snowflake } from 'lucide-react';
import { fetchGoal, type GoalStatus } from '../api/goal';
import { goalFraction, nextFreezeAt, utcDayLabel } from '@/lib/dailyGoal';
import { onLearningAction } from '@/lib/learningActions';
import { cn } from '@/lib/utils';

interface Props {
  /** Opens the Account page, where the goal is picked. Left out, there's no "Change goal" link. */
  onChangeGoal?: () => void;
}

// Ring size. The circumference sets how much of the stroke is drawn for the fraction done.
const SIZE = 56;
const STROKE = 6;
const RADIUS = (SIZE - STROKE) / 2;
const CIRCUMFERENCE = 2 * Math.PI * RADIUS;

/**
 * The daily goal in the sidebar's "Your progress" box: a ring with "4 of 5 today", the streak and
 * its freezes. Loads its own numbers from the server and loads them again after each answer or
 * flashcard review (lib/learningActions), so it never counts anything itself.
 */
export default function DailyGoalProgress({ onChangeGoal }: Props) {
  const [status, setStatus] = useState<GoalStatus | null>(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    let mounted = true;
    const load = () => {
      fetchGoal()
        .then((value) => {
          if (!mounted) return;
          setStatus(value);
          setFailed(false);
        })
        .catch(() => mounted && setFailed(true));
    };
    load();
    const stop = onLearningAction(load);
    return () => {
      mounted = false;
      stop();
    };
  }, []);

  if (!status) {
    return failed ? <p className="text-xs text-muted-foreground">Couldn&apos;t load your daily goal.</p> : null;
  }

  const fraction = goalFraction(status.doneToday, status.dailyGoal);
  const lastFreeze = status.freezesUsed[0] ? utcDayLabel(status.freezesUsed[0]) : '';

  return (
    <div className="flex flex-col gap-3" data-testid="daily-goal">
      <div className="flex items-center gap-3">
        <div
          role="progressbar"
          aria-label="Daily goal"
          aria-valuemin={0}
          aria-valuemax={status.dailyGoal}
          aria-valuenow={Math.min(status.doneToday, status.dailyGoal)}
          aria-valuetext={`${status.doneToday} of ${status.dailyGoal} today`}
          className="relative shrink-0"
          style={{ width: SIZE, height: SIZE }}
        >
          <svg width={SIZE} height={SIZE} viewBox={`0 0 ${SIZE} ${SIZE}`} aria-hidden="true" className="-rotate-90">
            <circle cx={SIZE / 2} cy={SIZE / 2} r={RADIUS} fill="none" strokeWidth={STROKE} className="stroke-primary-soft" />
            <circle
              cx={SIZE / 2}
              cy={SIZE / 2}
              r={RADIUS}
              fill="none"
              strokeWidth={STROKE}
              strokeLinecap="round"
              strokeDasharray={CIRCUMFERENCE}
              strokeDashoffset={CIRCUMFERENCE * (1 - fraction)}
              className={cn('transition-[stroke-dashoffset] duration-300', status.met ? 'stroke-success' : 'stroke-primary')}
            />
          </svg>
          <span className="absolute inset-0 flex items-center justify-center text-sm font-semibold">
            {status.doneToday}/{status.dailyGoal}
          </span>
        </div>
        <div className="min-w-0">
          <p className="text-sm font-semibold">
            {status.doneToday} of {status.dailyGoal} today
          </p>
          <p className={cn('text-xs', status.met ? 'font-medium text-success' : 'text-muted-foreground')} role="status">
            {status.met ? 'Daily goal met. Nice work.' : `${status.dailyGoal - status.doneToday} more to reach your goal`}
          </p>
        </div>
      </div>

      <ul className="flex flex-col gap-1.5 text-xs">
        <li className="flex items-center gap-2">
          <Flame aria-hidden="true" className="size-4 text-primary" />
          {status.streak === 1 ? '1-day streak' : `${status.streak}-day streak`}
        </li>
        <li className="flex items-center gap-2">
          <Snowflake aria-hidden="true" className="size-4 text-primary" />
          {freezeLine(status)}
        </li>
        {lastFreeze && <li className="pl-6 text-muted-foreground">Freeze used on {lastFreeze}</li>}
      </ul>

      <div className="flex items-center justify-between gap-2">
        <p className="text-[11px] text-muted-foreground">Days end at midnight UTC.</p>
        {onChangeGoal && (
          <button type="button" className="cursor-pointer text-xs font-medium text-primary hover:underline" onClick={onChangeGoal}>
            Change goal
          </button>
        )}
      </div>
    </div>
  );
}

// "1 freeze saved", or when the next one comes if there's room for more.
function freezeLine(status: GoalStatus): string {
  const held = status.freezesHeld === 1 ? '1 freeze saved' : `${status.freezesHeld} freezes saved`;
  if (status.freezesHeld >= status.maxFreezes) return `${held} (the most you can hold)`;
  const next = `next at a ${nextFreezeAt(status.streak, status.freezeEveryDays)}-day streak`;
  return status.freezesHeld === 0 ? `No freezes yet, ${next}` : `${held}, ${next}`;
}
