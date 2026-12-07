// Review cards in the feed: a missed quiz question comes back after the 6th video of every 10
// (6, 16, 26...). Readings sit after the 5th and 10th and Flashcards after the 3rd and 8th, so a
// Review card never lands next to either. Kept apart from feedItems.ts so other feed cards can be
// added there without touching this.

import type { DueQuestion } from '../api/missedQuestions';
import type { FeedItem } from './feedItems';

/** One Review spot per this many videos. */
export const VIDEOS_PER_REVIEW = 10;
/** The spot is right after this video of each group of VIDEOS_PER_REVIEW. */
export const REVIEW_AFTER_VIDEO = 6;

/** A question's key: its video plus its number in that video's quiz. */
export function reviewKey(question: { youtubeId: string; questionIndex: number }): string {
  return `${question.youtubeId}:${question.questionIndex}`;
}

/** How many Review spots `videoCount` loaded videos reach (after video 6, 16, 26...). */
export function reviewSlots(videoCount: number, every = VIDEOS_PER_REVIEW, after = REVIEW_AFTER_VIDEO): number {
  return videoCount < after ? 0 : Math.floor((videoCount - after) / every) + 1;
}

/**
 * The feed's cards with a Review card in each spot that has a question. `slots[k]` is spot k's
 * question, or null when there was nothing due for it (that spot just has no card).
 */
export function insertReviewCards(
  items: FeedItem[],
  slots: (DueQuestion | null)[],
  every = VIDEOS_PER_REVIEW,
  after = REVIEW_AFTER_VIDEO,
): FeedItem[] {
  if (!slots.some(Boolean)) return items;
  const withReviews: FeedItem[] = [];
  for (const item of items) {
    withReviews.push(item);
    if (item.kind !== 'video' || (item.videoIndex + 1) % every !== after % every) continue;
    const question = slots[Math.floor(item.videoIndex / every)];
    if (question) withReviews.push({ kind: 'review', question });
  }
  return withReviews;
}

/** "tomorrow" or "in 3 days", for when a question pushed back by a wrong retry comes back. */
export function comesBack(dueAt: string | null, now = Date.now()): string | null {
  if (!dueAt) return null;
  const time = Date.parse(dueAt);
  if (Number.isNaN(time)) return null;
  const days = Math.max(1, Math.round((time - now) / (24 * 60 * 60 * 1000)));
  return days === 1 ? 'tomorrow' : `in ${days} days`;
}

/**
 * When a question that isn't due yet comes back, for the Review tab: "in a few minutes" for a
 * fresh miss (due 10 minutes after it), otherwise like comesBack ("tomorrow", "in 3 days").
 */
export function comesBackLabel(dueAt: string, now = Date.now()): string | null {
  const time = Date.parse(dueAt);
  if (Number.isNaN(time)) return null;
  if (time - now < 60 * 60 * 1000) return 'in a few minutes';
  return comesBack(dueAt, now);
}
