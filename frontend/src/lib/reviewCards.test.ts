import { describe, expect, it } from 'vitest';
import type { FeedVideo } from '../api/feed';
import type { FeedFlashcard } from '../api/flashcards';
import type { TopicMastery } from '../api/mastery';
import type { DueQuestion } from '../api/missedQuestions';
import type { Reading } from '../api/readings';
import { insertCheckpoints, interleaveFeed, sameItem, videoIndexAt, type FeedItem } from './feedItems';
import { comesBack, comesBackLabel, insertReviewCards, reviewKey, reviewSlots } from './reviewCards';

const videos: FeedVideo[] = Array.from({ length: 30 }, (_, i) => ({
  youtubeId: `video${String(i).padStart(6, '0')}`,
  title: `Video ${i}`,
  channelTitle: 'Test Channel',
}));

function question(n: number, questionIndex = 0): DueQuestion {
  return {
    youtubeId: `missed${String(n).padStart(5, '0')}`,
    videoTitle: `Missed video ${n}`,
    creator: 'Test Channel',
    questionIndex,
    question: `Question ${n}?`,
    options: ['a', 'b', 'c', 'd'],
    yourChoice: 1,
    missedAt: '2026-12-01T12:00:00Z',
    misses: 0,
  };
}

const reading: Reading = {
  id: 1, topicId: 1, topicName: 'Math', source: 'wikipedia', sourceName: 'Wikipedia', title: 'Math', extract: 'Text.',
  url: 'https://en.wikipedia.org/?curid=1', license: 'CC BY-SA 4.0', licenseUrl: 'https://creativecommons.org/licenses/by-sa/4.0/',
};

// Which video (1-based) each Review card comes right after.
function reviewsAfter(items: FeedItem[]) {
  return items.flatMap((item, i) => (item.kind === 'review' ? [videoIndexAt(items, i - 1) + 1] : []));
}

describe('reviewSlots', () => {
  it('counts one spot at video 6, 16, 26...', () => {
    expect(reviewSlots(0)).toBe(0);
    expect(reviewSlots(5)).toBe(0);
    expect(reviewSlots(6)).toBe(1);
    expect(reviewSlots(15)).toBe(1);
    expect(reviewSlots(16)).toBe(2);
    expect(reviewSlots(26)).toBe(3);
  });
});

describe('insertReviewCards', () => {
  it('puts each spot after the 6th video of its 10', () => {
    const items = insertReviewCards(interleaveFeed(videos, [], []), [question(1), question(2), question(3)]);
    expect(reviewsAfter(items)).toEqual([6, 16, 26]);
    expect(items.filter((item) => item.kind === 'review').map((item) => item.kind === 'review' && item.question.question))
      .toEqual(['Question 1?', 'Question 2?', 'Question 3?']);
  });

  it('leaves a spot with nothing due empty, with no placeholder', () => {
    const items = insertReviewCards(interleaveFeed(videos, [], []), [null, question(2)]);
    expect(reviewsAfter(items)).toEqual([16]);
    expect(items).toHaveLength(videos.length + 1);
  });

  it('returns the feed as it was when there is nothing to review', () => {
    const feed = interleaveFeed(videos, [], []);
    expect(insertReviewCards(feed, [])).toBe(feed);
    expect(insertReviewCards(feed, [null, null])).toBe(feed);
  });

  it('never lands next to a Quick read or Flashcards card', () => {
    const flashcard = { id: 1 } as FeedFlashcard;
    const feed = interleaveFeed(videos, [reading, { ...reading, id: 2 }], [[flashcard], [{ id: 2 } as FeedFlashcard]]);
    const items = insertReviewCards(feed, [question(1), question(2)]);
    items.forEach((item, i) => {
      if (item.kind !== 'review') return;
      expect(items[i - 1].kind).toBe('video');
      expect(items[i + 1].kind).toBe('video');
    });
    expect(reviewsAfter(items)).toEqual([6, 16]);
  });

  it('only fills the spots the loaded videos reach', () => {
    const items = insertReviewCards(interleaveFeed(videos.slice(0, 8), [], []), [question(1), question(2)]);
    expect(reviewsAfter(items)).toEqual([6]);
  });
});

describe('review helpers', () => {
  it('keys a question by its video and number', () => {
    expect(reviewKey(question(1, 3))).toBe('missed00001:3');
  });

  it('knows the same Review card when the feed is rebuilt', () => {
    const items = insertReviewCards(interleaveFeed(videos, [], []), [question(1)]);
    const again = insertReviewCards(interleaveFeed(videos, [], []), [{ ...question(1) }]);
    expect(sameItem(items[6], again[6])).toBe(true);
    expect(sameItem(items[6], { kind: 'review', question: question(1, 2) })).toBe(false);
    expect(sameItem(items[6], items[5])).toBe(false);
  });

  it('says when a pushed back question comes back', () => {
    const now = Date.parse('2026-12-06T12:00:00Z');
    expect(comesBack('2026-12-07T12:00:00Z', now)).toBe('tomorrow');
    expect(comesBack('2026-12-09T12:00:00Z', now)).toBe('in 3 days');
    expect(comesBack('2026-12-13T12:00:00Z', now)).toBe('in 7 days');
    // a clock that's a bit off never says "in 0 days"
    expect(comesBack('2026-12-06T12:00:00Z', now)).toBe('tomorrow');
    expect(comesBack(null, now)).toBeNull();
    expect(comesBack('not a date', now)).toBeNull();
  });

  it('says a fresh miss comes back in a few minutes on the Review tab', () => {
    const now = Date.parse('2026-12-06T12:00:00Z');
    expect(comesBackLabel('2026-12-06T12:08:00Z', now)).toBe('in a few minutes');
    expect(comesBackLabel('2026-12-07T12:00:00Z', now)).toBe('tomorrow');
    expect(comesBackLabel('2026-12-09T12:00:00Z', now)).toBe('in 3 days');
    expect(comesBackLabel('not a date', now)).toBeNull();
  });
});

describe('review and checkpoint cards together', () => {
  it('keeps each in its own spot, since both count videos and not items', () => {
    const topic = { topicId: 25, topic: 'Algebra 2' } as TopicMastery;
    const items = insertCheckpoints(insertReviewCards(interleaveFeed(videos.slice(0, 10), [], []), [question(1)]), [topic]);
    const kinds = items.map((item) => item.kind);
    // review after video 6, checkpoint after video 9
    expect(kinds.indexOf('review')).toBe(6);
    expect(kinds.indexOf('checkpoint')).toBe(10);
    expect(videoIndexAt(items, 11)).toBe(9);
  });
});
