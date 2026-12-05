import { afterEach, describe, expect, it, vi } from 'vitest';
import { fetchReadings, type Reading } from './readings';

// Swaps in a fake fetch that answers every request with this body, and returns it so the test
// can check what was sent.
function fakeFetch(body: unknown) {
  const fetchMock = vi.fn().mockResolvedValue(new Response(JSON.stringify(body), { status: 200 }));
  vi.stubGlobal('fetch', fetchMock);
  return fetchMock;
}

afterEach(() => {
  vi.unstubAllGlobals();
});

const reading: Reading = {
  id: 1,
  topicId: 1,
  topicName: 'Math',
  source: 'wikipedia',
  sourceName: 'Wikipedia',
  title: 'Mathematics',
  extract: 'Mathematics is a field of study.',
  url: 'https://en.wikipedia.org/?curid=18831',
  license: 'CC BY-SA 4.0',
  licenseUrl: 'https://creativecommons.org/licenses/by-sa/4.0/',
};

const paper: Reading = {
  ...reading,
  id: 2,
  source: 'arxiv',
  sourceName: 'arXiv',
  title: 'An introduction to spinors',
  url: 'https://arxiv.org/abs/1312.3824',
  license: 'CC0 1.0',
  licenseUrl: 'https://creativecommons.org/publicdomain/zero/1.0/',
};

describe('readings api', () => {
  it('asks for the topics with the seed', async () => {
    const fetchMock = fakeFetch({ readings: [reading] });
    expect(await fetchReadings([1, 2], 42)).toEqual([reading]);
    expect(fetchMock.mock.calls[0][0]).toBe('/api/readings?topics=1%2C2&seed=42');
  });

  it('drops readings whose link is not a Wikipedia article', async () => {
    fakeFetch({
      readings: [
        { ...reading, url: 'javascript:alert(1)' },
        { ...reading, url: 'https://evil.example.com/?curid=1' },
        { ...reading, url: 'https://en.wikipedia.org.evil.example.com/?curid=1' },
        { ...reading, url: 'https://en.wikipedia.org/?curid=1&x=2' },
        reading,
      ],
    });
    expect(await fetchReadings([1], 0)).toEqual([reading]);
  });

  it('checks each link against its own source', async () => {
    const book = { ...reading, id: 3, source: 'wikibooks' as const, url: 'https://en.wikibooks.org/?curid=575' };
    const lesson = { ...reading, id: 4, source: 'wikiversity' as const, url: 'https://en.wikiversity.org/?curid=2650' };
    fakeFetch({
      readings: [
        paper,
        book,
        lesson,
        { ...paper, url: 'https://arxiv.org/abs/1312.3824?x=1' },
        { ...paper, url: 'https://arxiv.org/abs/../evil' },
        // a Wikipedia link on a Wikibooks reading
        { ...book, url: 'https://en.wikipedia.org/?curid=1' },
        { ...reading, source: 'example' },
        { ...reading, licenseUrl: 'https://evil.example.com/license' },
      ],
    });
    expect(await fetchReadings([1], 0)).toEqual([paper, book, lesson]);
  });
});
