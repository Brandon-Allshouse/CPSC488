// The daily goal and streak freezes (see "Daily goal API" in docs/api.md).

import { request } from './client';

/** The four goals, learning actions per UTC day. Must match DailyGoal.java and the CHECK in R__schema.sql. */
export const DAILY_GOALS = [3, 5, 10, 20] as const;
export type DailyGoalValue = (typeof DAILY_GOALS)[number];

/** One choice on the Account page, like { actions: 5, name: "Regular" }. */
export interface GoalChoice {
  actions: number;
  name: string;
}

/** Where you are today. Everything is worked out on the server from what you've done. */
export interface GoalStatus {
  /** Today's UTC date, like "2026-12-07". Days end at midnight UTC. */
  today: string;
  dailyGoal: number;
  choices: GoalChoice[];
  /** Learning actions so far today. */
  doneToday: number;
  met: boolean;
  /** Days in a row with a right first answer, 0 once it has ended. */
  streak: number;
  freezesHeld: number;
  maxFreezes: number;
  /** A freeze is earned each time the streak reaches a multiple of this many days. */
  freezeEveryDays: number;
  /** UTC dates a freeze was spent on in the last 30 days, newest first. */
  freezesUsed: string[];
}

/** Your goal, today's count and your streak. Spends any freeze owed for a missed day first. */
export function fetchGoal(): Promise<GoalStatus> {
  return request<GoalStatus>('/api/me/goal');
}

/** Saves a new daily goal and returns the status with it. */
export function setDailyGoal(dailyGoal: DailyGoalValue): Promise<GoalStatus> {
  return request<GoalStatus>('/api/me/goal', { method: 'PUT', body: JSON.stringify({ dailyGoal }) });
}
