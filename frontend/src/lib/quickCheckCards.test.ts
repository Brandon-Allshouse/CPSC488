import { describe, expect, it } from 'vitest';
import type { FeedVideo } from '../api/feed';
import type { QuickCheck } from '../api/quickChecks';
import { CHECKPOINT_AFTER_VIDEO, FLASHCARDS_AFTER_VIDEO, sameItem, VIDEOS_PER_READING, type FeedItem } from './feedItems';
import { insertQuickChecks, QUICK_CHECK_AFTER_VIDEO, quickCheckCardId, VIDEOS_PER_QUICK_CHECK } from './quickCheckCards';
import { REVIEW_AFTER_VIDEO } from './reviewCards';

function videos(count: number): FeedItem[] {
  return Array.from({ length: count }, (_, i) => ({
    kind: 'video' as const,
    video: { youtubeId: `video${String(i + 1).padStart(6, '0')}`, title: `Video ${i + 1}` } as FeedVideo,
    videoIndex: i,
  }));
}

function check(id: number): QuickCheck {
  return {
    id,
    question: `Question ${id}?`,
    options: ['A', 'B', 'C', 'D'],
    topicId: 1,
    topicName: 'Math',
    source: 'wikipedia',
    sourceName: 'Wikipedia',
    license: 'CC BY-SA 4.0',
    licenseUrl: 'https://creativecommons.org/licenses/by-sa/4.0/',
    title: 'Mathematics',
    url: 'https://en.wikipedia.org/?curid=1',
  };
}

/** Where each question landed: the number of the video just before it. */
function spots(items: FeedItem[]): number[] {
  return items.flatMap((item, i) => {
    const before = items[i - 1];
    return item.kind === 'quickCheck' && before?.kind === 'video' ? [before.videoIndex + 1] : [];
  });
}

describe('insertQuickChecks', () => {
  it('puts the next question after the 7th video of every 10', () => {
    const items = insertQuickChecks(videos(30), [check(1), check(2), check(3)]);
    expect(spots(items)).toEqual([7, 17, 27]);
    expect(items.filter((item) => item.kind === 'quickCheck').map((item) => item.kind === 'quickCheck' && item.check.id))
      .toEqual([1, 2, 3]);
  });

  it('skips the spots it has no question for, and changes nothing with none', () => {
    const items = videos(30);
    expect(insertQuickChecks(items, [])).toBe(items);
    expect(spots(insertQuickChecks(items, [check(1)]))).toEqual([7]);
    // too few videos to reach a spot
    expect(spots(insertQuickChecks(videos(6), [check(1)]))).toEqual([]);
  });

  it('keeps a question in its spot when more videos load', () => {
    const before = insertQuickChecks(videos(10), [check(1), check(2)]);
    const after = insertQuickChecks(videos(20), [check(1), check(2)]);
    expect(before.findIndex((item) => item.kind === 'quickCheck')).toBe(after.findIndex((item) => item.kind === 'quickCheck'));
  });

  it('uses a spot no other card takes', () => {
    // every spot the other cards use in a group of 10 videos
    const taken = [FLASHCARDS_AFTER_VIDEO, FLASHCARDS_AFTER_VIDEO + VIDEOS_PER_READING, VIDEOS_PER_READING,
      2 * VIDEOS_PER_READING, REVIEW_AFTER_VIDEO, CHECKPOINT_AFTER_VIDEO].map((n) => n % VIDEOS_PER_QUICK_CHECK);
    expect(taken).not.toContain(QUICK_CHECK_AFTER_VIDEO % VIDEOS_PER_QUICK_CHECK);
  });

  it('gives each question a safe element id and tells cards apart', () => {
    expect(quickCheckCardId(check(12))).toBe('quick-check-12');
    expect(sameItem({ kind: 'quickCheck', check: check(1) }, { kind: 'quickCheck', check: check(1) })).toBe(true);
    expect(sameItem({ kind: 'quickCheck', check: check(1) }, { kind: 'quickCheck', check: check(2) })).toBe(false);
  });
});
