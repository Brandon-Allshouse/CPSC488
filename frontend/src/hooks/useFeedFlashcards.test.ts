// @vitest-environment jsdom
import { renderHook, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { fetchFeedFlashcards, type FeedFlashcard } from '../api/flashcards';
import { FLASHCARDS_PAGE_SIZE, useFeedFlashcards } from './useFeedFlashcards';

vi.mock('../api/flashcards', () => ({ fetchFeedFlashcards: vi.fn() }));

function cards(count: number, from = 1): FeedFlashcard[] {
  return Array.from({ length: count }, (_, i) => ({
    id: from + i,
    front: `Term ${from + i}`,
    back: 'Meaning.',
    topicId: 1,
    topicName: 'Biology',
    source: 'wikipedia' as const,
    sourceName: 'Wikipedia',
    license: 'CC BY-SA 4.0',
    licenseUrl: 'https://creativecommons.org/licenses/by-sa/4.0/',
    title: 'Biology',
    url: 'https://en.wikipedia.org/?curid=1',
    saved: false,
  }));
}

afterEach(() => vi.resetAllMocks());

describe('useFeedFlashcards', () => {
  it('loads the first page for the topics and seed', async () => {
    vi.mocked(fetchFeedFlashcards).mockResolvedValue({ signedIn: true, cards: cards(5) });
    const { result } = renderHook(() => useFeedFlashcards([1, 2], 7, 8, 1));
    await waitFor(() => expect(result.current.cards).toHaveLength(5));
    expect(result.current.signedIn).toBe(true);
    expect(fetchFeedFlashcards).toHaveBeenCalledWith([1, 2], 7, 0);
    // a short page means there's nothing more, however much the feed wants
    expect(fetchFeedFlashcards).toHaveBeenCalledTimes(1);
  });

  it('asks for nothing without topics', () => {
    renderHook(() => useFeedFlashcards([], 7, 8, null));
    expect(fetchFeedFlashcards).not.toHaveBeenCalled();
  });

  it('asks for the next page only once the feed needs more cards', async () => {
    vi.mocked(fetchFeedFlashcards)
      .mockResolvedValueOnce({ signedIn: false, cards: cards(FLASHCARDS_PAGE_SIZE) })
      .mockResolvedValueOnce({ signedIn: false, cards: cards(4, FLASHCARDS_PAGE_SIZE + 1) });
    const { result, rerender } = renderHook(({ wanted }) => useFeedFlashcards([1], 7, wanted, null), {
      initialProps: { wanted: 8 },
    });
    await waitFor(() => expect(result.current.cards).toHaveLength(FLASHCARDS_PAGE_SIZE));
    expect(fetchFeedFlashcards).toHaveBeenCalledTimes(1);
    rerender({ wanted: FLASHCARDS_PAGE_SIZE + 4 });
    await waitFor(() => expect(result.current.cards).toHaveLength(FLASHCARDS_PAGE_SIZE + 4));
    expect(fetchFeedFlashcards).toHaveBeenLastCalledWith([1], 7, 1);
  });

  it('starts again for other topics or another user', async () => {
    vi.mocked(fetchFeedFlashcards).mockResolvedValueOnce({ signedIn: false, cards: cards(3) })
      .mockResolvedValueOnce({ signedIn: true, cards: cards(2, 100) });
    const { result, rerender } = renderHook(({ user }) => useFeedFlashcards([1], 7, 8, user), {
      initialProps: { user: null as number | null },
    });
    await waitFor(() => expect(result.current.cards).toHaveLength(3));
    rerender({ user: 5 });
    await waitFor(() => expect(result.current.cards.map((card) => card.id)).toEqual([100, 101]));
    expect(result.current.signedIn).toBe(true);
    expect(fetchFeedFlashcards).toHaveBeenLastCalledWith([1], 7, 0);
  });

  it("leaves the feed without flashcards when they can't be loaded", async () => {
    vi.mocked(fetchFeedFlashcards).mockRejectedValue(new Error('offline'));
    const { result } = renderHook(() => useFeedFlashcards([1], 7, 8, null));
    await waitFor(() => expect(fetchFeedFlashcards).toHaveBeenCalled());
    expect(result.current.cards).toEqual([]);
  });
});
