import { describe, expect, it } from 'vitest';
import type { FeedVideo } from '../api/feed';
import type { Reading } from '../api/readings';
import { interleaveReadings, itemIndexOfVideo, mixSources, sameItem, videoIndexAt } from './feedItems';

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
