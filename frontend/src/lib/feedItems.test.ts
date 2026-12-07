import { describe, expect, it } from 'vitest';
import type { FeedVideo } from '../api/feed';
import type { FeedFlashcard } from '../api/flashcards';
import type { TopicMastery } from '../api/mastery';
import type { Reading } from '../api/readings';
import {
  CARDS_PER_GROUP,
  groupFlashcards,
  insertCheckpoints,
  interleaveFeed,
  interleaveReadings,
  itemIndexOfVideo,
  mixSources,
  sameItem,
  videoIndexAt,
} from './feedItems';

const videos: FeedVideo[] = Array.from({ length: 12 }, (_, i) => ({
  youtubeId: `video${String(i).padStart(6, '0')}`,
  title: `Video ${i}`,
  channelTitle: 'Test Channel',
}));

function reading(n: number, source: Reading['source'] = 'wikipedia'): Reading {
  return {
    id: n,
    topicId: n,
    topicName: `Topic ${n}`,
    source,
    sourceName: source,
    title: `Article ${n}`,
    extract: 'Text.',
    url: `https://en.wikipedia.org/?curid=${n}`,
    license: 'CC BY-SA 4.0',
    licenseUrl: 'https://creativecommons.org/licenses/by-sa/4.0/',
  };
}

function kinds(items: ReturnType<typeof interleaveReadings>) {
  return items.map((item) => (item.kind === 'video' ? 'v' : 'r')).join('');
}

describe('interleaveReadings', () => {
  it('puts a reading after every five videos', () => {
    const items = interleaveReadings(videos, [reading(1), reading(2), reading(3)]);
    expect(kinds(items)).toBe('vvvvvrvvvvvrvv');
    expect(items[5]).toEqual({ kind: 'reading', reading: reading(1) });
    expect(items[11]).toEqual({ kind: 'reading', reading: reading(2) });
  });

  it('shows each reading once and then just videos', () => {
    expect(kinds(interleaveReadings(videos, [reading(1)]))).toBe('vvvvvrvvvvvvv');
  });

  it('is just the videos without readings', () => {
    expect(kinds(interleaveReadings(videos, []))).toBe('v'.repeat(12));
    expect(interleaveReadings([], [reading(1)])).toEqual([]);
  });

  it('never puts a reading first', () => {
    expect(kinds(interleaveReadings(videos.slice(0, 3), [reading(1)], 1))).toBe('vrvv');
  });
});

describe('mixSources', () => {
  it('takes turns between sources, keeping each source in order', () => {
    const list = [reading(1), reading(2), reading(3), reading(4, 'arxiv'), reading(5, 'wikibooks'), reading(6, 'arxiv')];
    expect(mixSources(list).map((r) => r.id)).toEqual([1, 4, 5, 2, 6, 3]);
  });

  it('leaves one source alone and keeps every reading', () => {
    expect(mixSources([reading(1), reading(2)]).map((r) => r.id)).toEqual([1, 2]);
    expect(mixSources([])).toEqual([]);
  });

  it('is used by the feed, so two readings from one site are not back to back', () => {
    const items = interleaveReadings(videos, [reading(1), reading(2), reading(3, 'wikiversity')]);
    const sources = items.flatMap((item) => (item.kind === 'reading' ? [item.reading.source] : []));
    expect(sources).toEqual(['wikipedia', 'wikiversity']);
  });

  it('tells two sources of one topic apart', () => {
    const items = interleaveReadings(videos, [reading(1), { ...reading(2, 'arxiv'), topicId: 1 }]);
    expect(sameItem(items[5], items[11])).toBe(false);
  });
});

describe('index helpers', () => {
  const items = interleaveReadings(videos, [reading(1), reading(2)]);

  it('maps a card to the video at or before it', () => {
    expect(videoIndexAt(items, 0)).toBe(0);
    expect(videoIndexAt(items, 4)).toBe(4);
    // the reading after video 4
    expect(videoIndexAt(items, 5)).toBe(4);
    expect(videoIndexAt(items, 6)).toBe(5);
    // past the end (scrolled to the loading message)
    expect(videoIndexAt(items, 100)).toBe(11);
    expect(videoIndexAt([], 3)).toBe(0);
  });

  it('tells whether two cards are the same', () => {
    const again = interleaveReadings(videos, [reading(1), reading(2)]);
    expect(sameItem(items[0], again[0])).toBe(true);
    expect(sameItem(items[5], again[5])).toBe(true);
    expect(sameItem(items[0], items[1])).toBe(false);
    expect(sameItem(items[5], items[11])).toBe(false);
    expect(sameItem(items[4], items[5])).toBe(false);
  });

  it('finds the card of a video', () => {
    expect(itemIndexOfVideo(items, 4)).toBe(4);
    expect(itemIndexOfVideo(items, 5)).toBe(6);
    expect(itemIndexOfVideo(items, 11)).toBe(13);
    expect(itemIndexOfVideo(items, 99)).toBe(-1);
  });
});

function flashcard(id: number): FeedFlashcard {
  return {
    id,
    front: `Term ${id}`,
    back: `Meaning ${id}.`,
    topicId: 1,
    topicName: 'Biology',
    source: 'wikipedia',
    sourceName: 'Wikipedia',
    license: 'CC BY-SA 4.0',
    licenseUrl: 'https://creativecommons.org/licenses/by-sa/4.0/',
    title: 'Biology',
    url: 'https://en.wikipedia.org/?curid=1',
    saved: false,
  };
}

function cardIds(count: number, from = 1) {
  return Array.from({ length: count }, (_, i) => flashcard(from + i));
}

// v for a video, r for a Quick read, f for a Flashcards card
function allKinds(items: ReturnType<typeof interleaveFeed>) {
  return items.map((item) => (item.kind === 'video' ? 'v' : item.kind === 'reading' ? 'r' : 'f')).join('');
}

describe('groupFlashcards', () => {
  it('splits the cards into groups of four, in order', () => {
    const groups = groupFlashcards(cardIds(8));
    expect(groups.map((group) => group.map((card) => card.id))).toEqual([[1, 2, 3, 4], [5, 6, 7, 8]]);
    expect(CARDS_PER_GROUP).toBe(4);
  });

  it('keeps a last group of three but drops one or two left over', () => {
    expect(groupFlashcards(cardIds(7)).map((group) => group.length)).toEqual([4, 3]);
    expect(groupFlashcards(cardIds(6)).map((group) => group.length)).toEqual([4]);
    expect(groupFlashcards(cardIds(2))).toEqual([]);
    expect(groupFlashcards([])).toEqual([]);
  });
});

describe('interleaveFeed', () => {
  it('puts flashcards after the third video of every five, never next to a Quick read', () => {
    const items = interleaveFeed(videos, [reading(1), reading(2)], groupFlashcards(cardIds(8)));
    expect(allKinds(items)).toBe('vvvfvvrvvvfvvrvv');
    const flashcards = items[3];
    expect(flashcards.kind === 'flashcards' && flashcards.cards.map((card) => card.id)).toEqual([1, 2, 3, 4]);
  });

  it('shows each group once, then no more Flashcards cards', () => {
    expect(allKinds(interleaveFeed(videos, [], groupFlashcards(cardIds(4))))).toBe('vvvf' + 'v'.repeat(9));
  });

  it('has no Flashcards cards when none are ready', () => {
    expect(allKinds(interleaveFeed(videos, [reading(1)], []))).toBe(allKinds(interleaveReadings(videos, [reading(1)])));
  });

  it('tells groups of flashcards apart, and from other cards', () => {
    const items = interleaveFeed(videos, [reading(1)], groupFlashcards(cardIds(8)));
    const again = interleaveFeed(videos, [reading(1)], groupFlashcards(cardIds(8)));
    expect(sameItem(items[3], again[3])).toBe(true);
    expect(sameItem(items[3], items[10])).toBe(false);
    expect(sameItem(items[3], items[6])).toBe(false);
    expect(sameItem(items[3], items[2])).toBe(false);
  });

  it('counts videos around Flashcards cards like around Quick reads', () => {
    const items = interleaveFeed(videos, [reading(1)], groupFlashcards(cardIds(4)));
    // the Flashcards card after video 2
    expect(videoIndexAt(items, 3)).toBe(2);
    expect(itemIndexOfVideo(items, 3)).toBe(4);
    expect(itemIndexOfVideo(items, 5)).toBe(7);
  });
});

function readyTopic(topicId: number, name: string): TopicMastery {
  return {
    topicId, topic: name, parent: null, level: 1, nextLevel: 2, rightAnswers: 3, rightNeeded: 3, videos: 2,
    videosNeeded: 2, status: 'ready', hint: '', retryAt: null, needsPractice: false, lastPracticed: null,
  };
}

describe('insertCheckpoints', () => {
  const many: FeedVideo[] = Array.from({ length: 25 }, (_, i) => ({
    youtubeId: `video${String(i).padStart(6, '0')}`,
    title: `Video ${i}`,
    channelTitle: 'Test Channel',
  }));
  // v video, r Quick read, f Flashcards, q Review card, c checkpoint, k Quick check
  function letters(items: ReturnType<typeof insertCheckpoints>) {
    return items.map((item) => ({ video: 'v', reading: 'r', flashcards: 'f', review: 'q', checkpoint: 'c', quickCheck: 'k' })[item.kind]).join('');
  }

  it('puts a checkpoint after the ninth video of every ten, with a video on each side', () => {
    const items = insertCheckpoints(
      interleaveFeed(many, [reading(1), reading(2), reading(3)], groupFlashcards(cardIds(20))),
      [readyTopic(25, 'Algebra 2'), readyTopic(28, 'Calculus')],
    );
    expect(letters(items)).toBe('vvvfvvr' + 'vvvfvc' + 'vr' + 'vvvfvvr' + 'vvvfvc' + 'v' + 'vvvfvv');
    const first = items.find((item) => item.kind === 'checkpoint');
    expect(first?.kind === 'checkpoint' && first.topic.topic).toBe('Algebra 2');
  });

  it('shows each topic once', () => {
    const items = insertCheckpoints(interleaveFeed(many, [], []), [readyTopic(25, 'Algebra 2')]);
    expect(items.filter((item) => item.kind === 'checkpoint')).toHaveLength(1);
  });

  it('leaves the feed alone with nothing ready', () => {
    const items = interleaveFeed(many, [reading(1)], []);
    expect(insertCheckpoints(items, [])).toBe(items);
  });

  it('tells checkpoint cards apart and still counts videos around them', () => {
    const items = insertCheckpoints(interleaveFeed(many, [], []), [readyTopic(25, 'Algebra 2'), readyTopic(28, 'Calculus')]);
    const again = insertCheckpoints(interleaveFeed(many, [], []), [readyTopic(25, 'Algebra 2')]);
    expect(sameItem(items[9], again[9])).toBe(true);
    expect(sameItem(items[9], items[20])).toBe(false);
    expect(sameItem(items[9], items[8])).toBe(false);
    expect(videoIndexAt(items, 9)).toBe(8);
    expect(itemIndexOfVideo(items, 9)).toBe(10);
  });
});
