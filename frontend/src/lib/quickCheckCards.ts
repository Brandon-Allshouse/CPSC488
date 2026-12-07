// Quick check cards in the feed: one question from a Quick read after the 7th video of every 10
// (7, 17, 27...). Every other spot near it is taken: Flashcards after the 3rd and 8th, Quick reads
// after the 5th and 10th, Review cards after the 6th and Checkpoint cards after the 9th. After the
// 7th there's a video on each side, so it never lands right next to another card. Kept apart from
// feedItems.ts like reviewCards.ts, so other feed cards can be added without touching this.

import type { QuickCheck } from '../api/quickChecks';
import type { FeedItem } from './feedItems';

/** One Quick check spot per this many videos. */
export const VIDEOS_PER_QUICK_CHECK = 10;
/** The spot is right after this video of each group of VIDEOS_PER_QUICK_CHECK. */
export const QUICK_CHECK_AFTER_VIDEO = 7;

/** The card's element id. Question ids are numbers, so it's always a safe id. */
export function quickCheckCardId(check: Pick<QuickCheck, 'id'>): string {
  return `quick-check-${check.id}`;
}

/**
 * The feed's cards with the next unused question after the 7th video of every 10, in the order
 * given (the backend already shuffled them by the feed's seed). Each question shows once; with
 * none ready the cards are unchanged and the spots are simply skipped.
 */
export function insertQuickChecks(
  items: FeedItem[],
  checks: QuickCheck[],
  every = VIDEOS_PER_QUICK_CHECK,
  after = QUICK_CHECK_AFTER_VIDEO,
): FeedItem[] {
  if (checks.length === 0) return items;
  const out: FeedItem[] = [];
  for (const item of items) {
    out.push(item);
    if (item.kind !== 'video' || (item.videoIndex + 1) % every !== after % every) continue;
    // spot k always gets question k, so a question doesn't move when more videos load
    const check = checks[Math.floor(item.videoIndex / every)];
    if (check) out.push({ kind: 'quickCheck', check });
  }
  return out;
}
