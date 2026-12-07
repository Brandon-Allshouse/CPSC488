// The feed is a list of videos with a Quick read and a Flashcards card slipped in every few videos.
// These helpers build that list and translate between a position in it and a position among the
// videos alone (the Up next column counts videos, not cards).

import type { FeedVideo } from '../api/feed';
import type { FeedFlashcard } from '../api/flashcards';
import type { DueQuestion } from '../api/missedQuestions';
import type { TopicMastery } from '../api/mastery';
import type { QuickCheck } from '../api/quickChecks';
import type { Reading } from '../api/readings';
import { reviewKey } from './reviewCards';

/** A Quick read after every this many videos: often enough to notice, rare enough not to annoy. */
export const VIDEOS_PER_READING = 5;
/**
 * A Flashcards card comes as often, but after the 3rd video of each 5 (3, 8, 13...), so it's never
 * right next to a Quick read (after the 5th): there are always two videos between them.
 */
export const FLASHCARDS_AFTER_VIDEO = 3;
/** How many cards one Flashcards card holds: a quick round, not a study session. */
export const CARDS_PER_GROUP = 4;
/** A group smaller than this isn't worth a card of its own, so the last few cards are left out. */
export const MIN_CARDS_PER_GROUP = 3;

/** One card in the feed. videoIndex is the video's place among the videos alone, skipping the others. */
export type FeedItem =
  | { kind: 'video'; video: FeedVideo; videoIndex: number }
  | { kind: 'reading'; reading: Reading }
  | { kind: 'flashcards'; cards: FeedFlashcard[] }
  // added by insertReviewCards (lib/reviewCards.ts)
  | { kind: 'review'; question: DueQuestion }
  // added by insertCheckpoints
  | { kind: 'checkpoint'; topic: TopicMastery }
  // added by insertQuickChecks (lib/quickCheckCards.ts)
  | { kind: 'quickCheck'; check: QuickCheck };

/**
 * The feed's cards split into groups of CARDS_PER_GROUP, in the order given (the backend already
 * shuffled them by the feed's seed). A short last group under MIN_CARDS_PER_GROUP is dropped.
 */
export function groupFlashcards(cards: FeedFlashcard[], size = CARDS_PER_GROUP): FeedFlashcard[][] {
  const groups: FeedFlashcard[][] = [];
  for (let start = 0; start < cards.length; start += size) {
    const group = cards.slice(start, start + size);
    if (group.length >= Math.min(size, MIN_CARDS_PER_GROUP)) groups.push(group);
  }
  return groups;
}

/**
 * The readings taking turns between sources (Wikipedia, then Wikibooks, then arXiv, then
 * Wikipedia again...), each source's in the order given, so the feed shows variety instead of a
 * run from one site. The backend already sends them this way; this keeps it so whatever it sends.
 * Sources take their turns in the order they first appear.
 */
export function mixSources(readings: Reading[]): Reading[] {
  const bySource = new Map<string, Reading[]>();
  for (const reading of readings) {
    const list = bySource.get(reading.source);
    if (list) list.push(reading);
    else bySource.set(reading.source, [reading]);
  }
  const queues = [...bySource.values()];
  const mixed: Reading[] = [];
  for (let turn = 0; mixed.length < readings.length; turn++) {
    for (const queue of queues) {
      if (turn < queue.length) mixed.push(queue[turn]);
    }
  }
  return mixed;
}

/**
 * Videos in order, with the next unused reading after every `every` videos, taking turns between
 * sources (see mixSources). Each reading shows once; when they run out the feed is just videos.
 * A reading only comes after a video, so the feed always opens with a video.
 */
export function interleaveReadings(videos: FeedVideo[], readings: Reading[], every = VIDEOS_PER_READING): FeedItem[] {
  return interleaveFeed(videos, readings, [], every);
}

/**
 * Videos with Quick reads (see interleaveReadings) and Flashcards cards: the next unused group of
 * cards after the FLASHCARDS_AFTER_VIDEO-th video of every `every`. Each group shows once; with no
 * cards ready there are simply no Flashcards cards.
 */
export function interleaveFeed(
  videos: FeedVideo[],
  readings: Reading[],
  flashcardGroups: FeedFlashcard[][],
  every = VIDEOS_PER_READING,
): FeedItem[] {
  const items: FeedItem[] = [];
  const mixed = mixSources(readings);
  let usedReadings = 0;
  let usedGroups = 0;
  videos.forEach((video, videoIndex) => {
    items.push({ kind: 'video', video, videoIndex });
    const place = (videoIndex + 1) % every;
    if (place === FLASHCARDS_AFTER_VIDEO % every && usedGroups < flashcardGroups.length) {
      items.push({ kind: 'flashcards', cards: flashcardGroups[usedGroups++] });
    } else if (place === 0 && usedReadings < mixed.length) {
      items.push({ kind: 'reading', reading: mixed[usedReadings++] });
    }
  });
  return items;
}

/**
 * The video at or just before this card, for "Video 3 of 20". On a reading that's the video
 * before it, so Up next lists the videos after the reading. 0 for an empty feed.
 */
export function videoIndexAt(items: FeedItem[], itemIndex: number): number {
  for (let i = Math.min(itemIndex, items.length - 1); i >= 0; i--) {
    const item = items[i];
    if (item.kind === 'video') return item.videoIndex;
  }
  return 0;
}

/** True if both are the same card: the same video, the same reading or the same group of flashcards. */
export function sameItem(a: FeedItem, b: FeedItem): boolean {
  if (a.kind === 'video' && b.kind === 'video') return a.video.youtubeId === b.video.youtubeId;
  if (a.kind === 'reading' && b.kind === 'reading') return a.reading.id === b.reading.id;
  if (a.kind === 'flashcards' && b.kind === 'flashcards') return a.cards[0]?.id === b.cards[0]?.id;
  if (a.kind === 'review' && b.kind === 'review') return reviewKey(a.question) === reviewKey(b.question);
  if (a.kind === 'checkpoint' && b.kind === 'checkpoint') return a.topic.topicId === b.topic.topicId;
  if (a.kind === 'quickCheck' && b.kind === 'quickCheck') return a.check.id === b.check.id;
  return false;
}

/** Where a video is in the list of cards, to scroll to it. -1 if it isn't there. */
export function itemIndexOfVideo(items: FeedItem[], videoIndex: number): number {
  return items.findIndex((item) => item.kind === 'video' && item.videoIndex === videoIndex);
}

/**
 * "Checkpoint ready" cards come after the 9th video of every 10 (9, 19, 29...). Not after the 8th:
 * that's where a Flashcards card goes (3, 8, 13...), and the 10th is followed by a Quick read, so
 * the 9th is the one spot with a video on each side.
 */
export const VIDEOS_PER_CHECKPOINT = 10;
export const CHECKPOINT_AFTER_VIDEO = 9;

/**
 * The feed's cards with a checkpoint card for each ready topic, in the order given, one per
 * VIDEOS_PER_CHECKPOINT videos. Each topic shows once; with none ready the cards are unchanged.
 * Kept apart from interleaveFeed so other kinds of card can be added without touching this.
 */
export function insertCheckpoints(items: FeedItem[], topics: TopicMastery[]): FeedItem[] {
  if (topics.length === 0) return items;
  const out: FeedItem[] = [];
  let used = 0;
  for (const item of items) {
    out.push(item);
    if (item.kind === 'video' && used < topics.length
      && (item.videoIndex + 1) % VIDEOS_PER_CHECKPOINT === CHECKPOINT_AFTER_VIDEO) {
      out.push({ kind: 'checkpoint', topic: topics[used++] });
    }
  }
  return out;
}
