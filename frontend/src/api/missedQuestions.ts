import { request } from './client';

// Questions come from the LLM and titles from YouTube: render every string as plain text only.
// The list never includes the right answer; the backend only reveals it after a retry.
export interface MissedQuestion {
  youtubeId: string;
  videoTitle: string;
  // The channel name, so the feed can show it when it opens a video it hasn't loaded yet.
  creator: string;
  questionIndex: number;
  question: string;
  options: string[];
  /** The wrong option picked on the first, scored try (0-3). */
  yourChoice: number;
  missedAt: string;
}
/** The missed questions from one topic's videos. */
export interface MissedTopic {
  topicId: number;
  topic: string;
  subject: string | null;
  questions: MissedQuestion[];
}
/** The whole review list, grouped by topic. */
export interface MissedQuestions {
  total: number;
  topics: MissedTopic[];
}
/** What a retry gets back. The right answer is only revealed here, after the user has tried again. */
export interface RetryResult {
  correct: boolean;
  answerIndex: number;
  explanation: string;
  /** True when a right retry took the question off the list. */
  cleared: boolean;
  /** When a wrong retry's question comes back for review (null once cleared). */
  dueAt: string | null;
}
/** A missed question due for review now, for a Review card in the feed. Never has the answer. */
export interface DueQuestion extends MissedQuestion {
  /** Wrong retries so far; 0 if it hasn't been retried. */
  misses: number;
}

/** The signed-in user's missed quiz questions, grouped by topic (at most 200). */
export function fetchMissedQuestions(): Promise<MissedQuestions> {
  return request<MissedQuestions>('/api/me/missed-questions');
}

/** Up to `limit` (1-20) missed questions due for review now, oldest first, spread across videos. */
export async function fetchDueQuestions(limit: number): Promise<DueQuestion[]> {
  const answer = await request<{ questions: DueQuestion[] }>(`/api/me/review/due?limit=${encodeURIComponent(limit)}`);
  return answer.questions;
}

/** Retries one missed question. Retries never change points. */
export function retryMissedQuestion(youtubeId: string, question: number, choice: number): Promise<RetryResult> {
  return request<RetryResult>(`/api/me/missed-questions/${encodeURIComponent(youtubeId)}/answers`, {
    method: 'POST',
    body: JSON.stringify({ question, choice }),
  });
}
