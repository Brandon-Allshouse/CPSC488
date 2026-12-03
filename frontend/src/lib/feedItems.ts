// The feed is a list of videos with a Quick read slipped in every few videos. These helpers build
// that list and translate between a position in it and a position among the videos alone (the Up
// next column counts videos, not cards).

import type { FeedVideo } from '../api/feed';
import type { Reading } from '../api/readings';

/** A Quick read after every this many videos: often enough to notice, rare enough not to annoy. */
export const VIDEOS_PER_READING = 5;

/** One card in the feed. videoIndex is the video's place among the videos alone, skipping readings. */
export type FeedItem =
  | { kind: 'video'; video: FeedVideo; videoIndex: number }
  | { kind: 'reading'; reading: Reading };

/**
 * Videos in order, with the next unused reading after every `every` videos. Each reading shows
 * once; when they run out the feed is just videos. A reading only comes after a video, so the
 * feed always opens with a video.
 */
export function interleaveReadings(videos: FeedVideo[], readings: Reading[], every = VIDEOS_PER_READING): FeedItem[] {
  const items: FeedItem[] = [];
  let used = 0;
  videos.forEach((video, videoIndex) => {
    items.push({ kind: 'video', video, videoIndex });
    if ((videoIndex + 1) % every === 0 && used < readings.length) {
      items.push({ kind: 'reading', reading: readings[used++] });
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

/** True if both are the same card: the same video, or the same topic's reading. */
export function sameItem(a: FeedItem, b: FeedItem): boolean {
  if (a.kind === 'video' && b.kind === 'video') return a.video.youtubeId === b.video.youtubeId;
  if (a.kind === 'reading' && b.kind === 'reading') return a.reading.topicId === b.reading.topicId;
  return false;
}

/** Where a video is in the list of cards, to scroll to it. -1 if it isn't there. */
export function itemIndexOfVideo(items: FeedItem[], videoIndex: number): number {
  return items.findIndex((item) => item.kind === 'video' && item.videoIndex === videoIndex);
}
