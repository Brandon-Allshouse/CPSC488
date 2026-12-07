// Quick checks (see "Quick checks API" in docs/api.md): multiple-choice questions the backend's LLM
// writes from Quick reads, shown one at a time in the feed. Practice only: no points.

import { request } from './client';
import { notifyLearningAction } from '../lib/learningActions';
import { isArticleUrl, isLicenseUrl, type ReadingSourceId } from './readings';

// Questions and options were written by an LLM, and titles come from wikis and papers: only ever
// render them as plain text (normal JSX does this).

/** One question for the feed. Never has the answer: that only comes back after answering. */
export interface QuickCheck {
  id: number;
  question: string;
  /** Always 4. */
  options: string[];
  topicId: number;
  topicName: string;
  source: ReadingSourceId;
  /** "Wikibooks", as shown in the credit line */
  sourceName: string;
  license: string;
  licenseUrl: string;
  /** The page or paper the question was written from. */
  title: string;
  url: string;
}

/** GET /api/quick-checks */
export interface QuickChecks {
  signedIn: boolean;
  checks: QuickCheck[];
}

/** What the server says after checking an answer. */
export interface QuickCheckResult {
  correct: boolean;
  answerIndex: number;
  explanation: string;
  signedIn: boolean;
  /** True only for a signed-in user's right first answer to this question. */
  countsTowardGoal: boolean;
}

/** The most questions one request returns (QuickCheckController.MAX_LIMIT). */
export const MAX_QUICK_CHECKS = 20;

/**
 * Questions about these topics and their sub-topics, at most one per Quick read, in an order fixed
 * by `seed` (use the feed's). Signed-in users don't get ones they answered recently. A question
 * from an unknown source, with an unexpected link or without 4 options is dropped.
 */
export async function fetchQuickChecks(topicIds: number[], seed: number, limit = MAX_QUICK_CHECKS): Promise<QuickChecks> {
  const params = new URLSearchParams({ topics: topicIds.join(','), seed: String(seed), limit: String(limit) });
  const body = await request<QuickChecks>(`/api/quick-checks?${params}`);
  return {
    signedIn: body.signedIn === true,
    checks: body.checks.filter((check) =>
      isArticleUrl(check.url, check.source) && isLicenseUrl(check.licenseUrl)
      && Array.isArray(check.options) && check.options.length === 4),
  };
}

/** Sends one answer; the server checks it and only then says which option was right. */
export async function answerQuickCheck(checkId: number, choice: number): Promise<QuickCheckResult> {
  const result = await request<QuickCheckResult>(`/api/quick-checks/${encodeURIComponent(String(checkId))}/answer`, {
    method: 'POST',
    body: JSON.stringify({ choice }),
  });
  if (result.countsTowardGoal) notifyLearningAction();
  return result;
}

/** One saved question as admins see it, answer included. */
export interface AdminQuickCheck {
  id: number;
  question: string;
  options: string[];
  answerIndex: number;
  explanation: string;
}

/** A set as admins see it (GET /api/admin/quick-checks). */
export interface AdminQuickCheckSet {
  id: number;
  readingId: number;
  title: string;
  topic: string;
  sourceName: string;
  model: string;
  createdAt: string;
  /** How many people answered any of its questions. */
  answeredBy: number;
  questions: AdminQuickCheck[];
}

/** The newest Quick check sets whose title matches the search (admins only). */
export async function fetchAdminQuickCheckSets(search: string): Promise<AdminQuickCheckSet[]> {
  const query = search.trim() ? `?q=${encodeURIComponent(search.trim())}` : '';
  const data = await request<{ sets: AdminQuickCheckSet[] }>(`/api/admin/quick-checks${query}`);
  return data.sets;
}

/** Deletes a set (and everyone's answers to it) so the background writer writes it again. */
export function rewriteQuickCheckSet(setId: number, reason: string): Promise<void> {
  return request<void>(`/api/admin/quick-checks/${encodeURIComponent(String(setId))}/rewrite`, {
    method: 'POST',
    body: JSON.stringify({ reason }),
  });
}
