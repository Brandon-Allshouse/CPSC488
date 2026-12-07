import { request } from './client';
import { notifyLearningAction } from '../lib/learningActions';
import type { QuestionType } from '../lib/questionTypes';

// Questions come from the LLM and titles from YouTube: render every string as plain text only.
// The list never includes the right answer; the backend only reveals it after a retry.
interface MissedQuestionBase {
  youtubeId: string;
  videoTitle: string;
  // The channel name, so the feed can show it when it opens a video it hasn't loaded yet.
  creator: string;
  questionIndex: number;
  /** How to show it (see StudyQuestion.type). Missing means multiple choice. */
  type?: QuestionType;
  question: string;
  options: string[];
  /** The wrong option picked on the first, scored try (0-3, or 0-1 for true/false). */
  yourChoice: number;
  missedAt: string;
}
/** One question on the Review tab's list. */
export interface MissedQuestion extends MissedQuestionBase {
  /** When it's due for review, by the same rules as the feed's Review cards. */
  dueAt: string;
  /** Whether it's due now, by the server's clock (so a wrong clock here can't change it). */
  due: boolean;
}
/** The missed questions from one topic's videos. */
export interface MissedTopic {
  topicId: number;
  topic: string;
  subject: string | null;
  questions: MissedQuestion[];
}
/** The whole review list, grouped by topic. `due` counts the questions due now. */
export interface MissedQuestions {
  total: number;
  due: number;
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
export interface DueQuestion extends MissedQuestionBase {
  /** Wrong retries so far; 0 if it hasn't been retried. */
  misses: number;
}

/** The signed-in user's missed quiz questions, grouped by topic (at most 200), each with when it's due. */
export function fetchMissedQuestions(): Promise<MissedQuestions> {
  return request<MissedQuestions>('/api/me/missed-questions');
}

/** Up to `limit` (1-20) missed questions due for review now, oldest first, spread across videos. */
export async function fetchDueQuestions(limit: number): Promise<DueQuestion[]> {
  const answer = await request<{ questions: DueQuestion[] }>(`/api/me/review/due?limit=${encodeURIComponent(limit)}`);
  return answer.questions;
}

/** Retries one missed question. Retries never change points. */
export async function retryMissedQuestion(youtubeId: string, question: number, choice: number): Promise<RetryResult> {
  const result = await request<RetryResult>(`/api/me/missed-questions/${encodeURIComponent(youtubeId)}/answers`, {
    method: 'POST',
    body: JSON.stringify({ question, choice }),
  });
  notifyLearningAction();
  return result;
}
