import { request } from './client';

// Topic mastery: earned levels per topic and the checkpoints between them (see "Topic mastery API"
// in docs/api.md). Topic names can be typed by users, questions come from the LLM and video titles
// from YouTube: render every string as plain text only.

/** What the next checkpoint in a topic is waiting for. */
export type MasteryStatus = 'ready' | 'open' | 'locked' | 'needs_videos' | 'cooldown' | 'top';

/** One topic the signed-in user has a level in. */
export interface TopicMastery {
  topicId: number;
  topic: string;
  /** The topic's parent when that isn't the subject (a third-level topic), else null. */
  parent: string | null;
  level: number;
  /** The level the next checkpoint leads to; null at the top level. */
  nextLevel: number | null;
  /** Right first answers since reaching this level, and how many unlock the checkpoint. */
  rightAnswers: number;
  rightNeeded: number;
  /** Different videos with a right answer, and how many unlock the checkpoint. */
  videos: number;
  videosNeeded: number;
  status: MasteryStatus;
  /** One plain sentence on what to do next. */
  hint: string;
  /** When a failed checkpoint can be tried again, while the wait lasts. */
  retryAt: string | null;
  /** No right answer or pass in this topic for 21 days. The level is kept. */
  needsPractice: boolean;
  lastPracticed: string | null;
}

/** A subject with its own level (videos directly in it) and its sub-subjects'. */
export interface SubjectMastery {
  subjectId: number;
  subject: string;
  own: TopicMastery | null;
  topics: TopicMastery[];
  topicsAtLevelTwo: number;
}

export interface MasteryOverview {
  maxLevel: number;
  summary: { topics: number; atLevelTwo: number; ready: number; needsPractice: number };
  openCheckpoint: { id: number; topicId: number; topic: string; toLevel: number; expiresAt: string } | null;
  subjects: SubjectMastery[];
}

/** An answer already given in a checkpoint, with the server's verdict. */
export interface CheckpointAnswer {
  choice: number;
  correct: boolean;
  answerIndex: number;
  explanation: string;
}

/** One checkpoint question. The right option only arrives once it's answered. */
export interface CheckpointQuestion {
  position: number;
  youtubeId: string;
  videoTitle: string;
  question: string;
  options: string[];
  answer: CheckpointAnswer | null;
}

export interface Checkpoint {
  id: number;
  topicId: number;
  topic: string;
  fromLevel: number;
  toLevel: number;
  expiresAt: string;
  /** Right answers needed to pass (4 of 5). */
  passMark: number;
  questions: CheckpointQuestion[];
}

export interface StartedCheckpoint {
  /** True when this was the open checkpoint, picked up again. */
  resumed: boolean;
  checkpoint: Checkpoint;
}

/** How a checkpoint ended: passed raises the level, failed starts a 1 hour wait, void counts for nothing. */
export type CheckpointResult = 'passed' | 'failed' | 'void';

/**
 * What an answer got back. `dropped` means the question's quiz was replaced, so it was taken out
 * and nothing was graded (correct, answerIndex and explanation are null then).
 */
export interface CheckpointAnswerResult {
  dropped: boolean;
  correct: boolean | null;
  answerIndex: number | null;
  explanation: string | null;
  /** Questions still in the checkpoint, how many are answered and how many right. */
  total: number;
  answered: number;
  right: number;
  finished: boolean;
  result: CheckpointResult | null;
  /** The topic's level after this answer. */
  level: number;
}

/** The signed-in user's levels, grouped by subject. */
export function fetchMastery(): Promise<MasteryOverview> {
  return request<MasteryOverview>('/api/me/mastery');
}

/** Starts the topic's next checkpoint, or picks up the open one. */
export function startCheckpoint(topicId: number): Promise<StartedCheckpoint> {
  return request<StartedCheckpoint>(`/api/me/mastery/topics/${encodeURIComponent(String(topicId))}/checkpoint`, {
    method: 'POST',
  });
}

/** Answers one checkpoint question. Checkpoint answers never change points. */
export function answerCheckpoint(checkpointId: number, question: number, choice: number): Promise<CheckpointAnswerResult> {
  return request<CheckpointAnswerResult>(`/api/me/mastery/checkpoints/${encodeURIComponent(String(checkpointId))}/answers`, {
    method: 'POST',
    body: JSON.stringify({ question, choice }),
  });
}

/** Every topic in the overview, subjects' own entries first in each subject. */
export function allTopics(overview: MasteryOverview): TopicMastery[] {
  return overview.subjects.flatMap((subject) => (subject.own ? [subject.own, ...subject.topics] : subject.topics));
}
