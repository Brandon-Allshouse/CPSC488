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
  topicId: 1,
  topicName: 'Math',
  title: 'Mathematics',
  extract: 'Mathematics is a field of study.',
  url: 'https://en.wikipedia.org/?curid=18831',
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
});
