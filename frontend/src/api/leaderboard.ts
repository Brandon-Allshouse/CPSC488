// The leaderboard endpoint (see the README's "How scoring works").

import { request } from './client';

/** One row. Only the username is shown, never anything else about the account. */
export interface LeaderboardEntry {
  /** Shared by people with the same points (1, 2, 2, 4). null if you have no points yet. */
  rank: number | null;
  username: string;
  points: number;
  /** Correct first answers in the period. */
  correct: number;
  /** Days in a row with a correct answer, 0 if the streak has ended. */
  streak: number;
}

/** One period's board (this week or all time). */
export interface LeaderboardBoard {
  /** The top 20. */
  top: LeaderboardEntry[];
  /** Your own row, even outside the top 20. null for guests. */
  you: LeaderboardEntry | null;
}

/** Everything the leaderboard page shows, both periods in one answer. */
export interface Leaderboard {
  /** When "this week" started (Monday 00:00 UTC), as an ISO date. */
  weekStart: string;
  week: LeaderboardBoard;
  allTime: LeaderboardBoard;
  /**
   * True when you turned off "Show me on the leaderboard": you still see your own place (and
   * yourself in the top list), but nobody else does. Always false for guests.
   */
  hidden: boolean;
}

/** This week's and the all-time leaderboard in one request. */
export async function fetchLeaderboard(): Promise<Leaderboard> {
  return request<Leaderboard>('/api/leaderboard');
}

/** Whether others can see you on the leaderboard ("Show me on the leaderboard" on the Account page). */
export async function fetchLeaderboardVisibility(): Promise<boolean> {
  const { showOnLeaderboard } = await request<{ showOnLeaderboard: boolean }>('/api/me/leaderboard-visibility');
  return showOnLeaderboard;
}

/** Turns "Show me on the leaderboard" on or off. Returns the saved value. */
export async function setLeaderboardVisibility(show: boolean): Promise<boolean> {
  const { showOnLeaderboard } = await request<{ showOnLeaderboard: boolean }>('/api/me/leaderboard-visibility', {
    method: 'PUT',
    body: JSON.stringify({ showOnLeaderboard: show }),
  });
  return showOnLeaderboard;
}
