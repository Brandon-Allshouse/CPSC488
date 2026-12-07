// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { notifyLearningAction } from '../lib/learningActions';
import { ApiError, request } from './client';
import {
  addToDeck,
  fetchAdminFlashcardSets,
  fetchDeck,
  fetchFeedFlashcards,
  removeFromDeck,
  reviewCard,
  rewriteFlashcardSet,
} from './flashcards';

vi.mock('./client', async (load) => ({ ...await load<typeof import('./client')>(), request: vi.fn() }));
beforeEach(() => vi.resetAllMocks());

function feedCard(id: number) {
  return {
    id,
    front: 'Chlorophyll',
    back: 'The green pigment.',
    topicId: 3,
    topicName: 'Biology',
    source: 'wikipedia' as const,
    sourceName: 'Wikipedia',
    license: 'CC BY-SA 4.0',
    licenseUrl: 'https://creativecommons.org/licenses/by-sa/4.0/',
    title: 'Chlorophyll',
    url: 'https://en.wikipedia.org/?curid=5',
    saved: false,
  };
}

describe('flashcards API', () => {
  it("asks for the feed's cards by topics, seed and page", async () => {
    vi.mocked(request).mockResolvedValue({ signedIn: true, cards: [feedCard(1)] });
    await expect(fetchFeedFlashcards([3, 4], 42, 1)).resolves.toEqual({ signedIn: true, cards: [feedCard(1)] });
    expect(request).toHaveBeenCalledWith('/api/flashcards?topics=3%2C4&seed=42&page=1');
    await fetchFeedFlashcards([3], 1);
    expect(request).toHaveBeenLastCalledWith('/api/flashcards?topics=3&seed=1&page=0');
  });

  it('drops cards with a link or license the backend never builds', async () => {
    vi.mocked(request).mockResolvedValue({
      signedIn: 'yes',
      cards: [
        feedCard(1),
        { ...feedCard(2), url: 'javascript:alert(1)' },
        { ...feedCard(3), url: 'https://evil.example/?curid=1' },
        { ...feedCard(4), source: 'blog' },
        { ...feedCard(5), licenseUrl: 'https://evil.example/license' },
        { ...feedCard(6), source: 'arxiv', url: 'https://arxiv.org/abs/2301.01234' },
      ],
    });
    const result = await fetchFeedFlashcards([3], 1);
    expect(result.cards.map((card) => card.id)).toEqual([1, 6]);
    // only a real true counts as signed in
    expect(result.signedIn).toBe(false);
  });

  it('keeps cards from OpenAlex works and takes a bad picture off a card', async () => {
    const image = {
      url: 'https://upload.wikimedia.org/wikipedia/commons/1/11/Chloroplast-new.jpg',
      width: 748,
      height: 501,
      license: 'CC BY-SA 3.0',
      artist: null,
      file: 'Chloroplast-new.jpg',
      filePage: 'https://commons.wikimedia.org/wiki/File:Chloroplast-new.jpg',
    };
    vi.mocked(request).mockResolvedValue({
      signedIn: true,
      cards: [
        { ...feedCard(1), image },
        { ...feedCard(2), image: { ...image, url: 'https://evil.example/x.jpg' } },
        {
          ...feedCard(3),
          source: 'openalex',
          url: 'https://openalex.org/works/W3005917828',
          license: 'CC BY',
          licenseUrl: 'https://creativecommons.org/licenses/by/4.0/',
        },
      ],
    });
    const result = await fetchFeedFlashcards([3], 1);
    expect(result.cards.map((card) => card.id)).toEqual([1, 2, 3]);
    expect(result.cards[0].image).toEqual(image);
    expect(result.cards[1].image).toBeNull();
  });

  it('loads the deck from the signed-in user route', async () => {
    await fetchDeck();
    expect(request).toHaveBeenCalledWith('/api/me/flashcards');
  });

  it('sends only the card ids when adding', async () => {
    vi.mocked(request).mockResolvedValue({ added: 2, total: 2 });
    await expect(addToDeck([3, 4])).resolves.toEqual({ added: 2, total: 2 });
    expect(request).toHaveBeenCalledWith('/api/me/flashcards', { method: 'POST', body: '{"cardIds":[3,4]}' });
  });

  it('sends only the result of a review; the server picks the box and date', async () => {
    await reviewCard(5, 'still_learning');
    expect(request).toHaveBeenCalledWith('/api/me/flashcards/5/review', { method: 'POST', body: '{"result":"still_learning"}' });
  });

  it('removes a card with DELETE', async () => {
    await removeFromDeck(7);
    expect(request).toHaveBeenCalledWith('/api/me/flashcards/7', { method: 'DELETE' });
  });

  it('searches and rewrites sets on the admin routes', async () => {
    vi.mocked(request).mockResolvedValue({ sets: [] });
    await expect(fetchAdminFlashcardSets('  ')).resolves.toEqual([]);
    expect(request).toHaveBeenCalledWith('/api/admin/flashcards');
    await fetchAdminFlashcardSets(' space & time ');
    expect(request).toHaveBeenCalledWith('/api/admin/flashcards?q=space%20%26%20time');
    await rewriteFlashcardSet(9, 'Wrong');
    expect(request).toHaveBeenCalledWith('/api/admin/flashcards/9/rewrite', { method: 'POST', body: '{"reason":"Wrong"}' });
  });

  it('passes errors like a full deck through unchanged', async () => {
    vi.mocked(request).mockRejectedValue(new ApiError(409, 'Your flashcards are full.'));
    await expect(addToDeck([1])).rejects.toEqual(new ApiError(409, 'Your flashcards are full.'));
  });
});

// The daily goal ring reloads after each learning action (lib/learningActions).
vi.mock('../lib/learningActions', () => ({ notifyLearningAction: vi.fn() }));

describe('daily goal nudge', () => {
  it('tells the daily goal after a review the server accepted, not after one that failed', async () => {
    vi.mocked(request).mockResolvedValue({});
    await reviewCard(7, 'got_it');
    expect(notifyLearningAction).toHaveBeenCalledTimes(1);
    vi.mocked(request).mockRejectedValue(new Error('offline'));
    await expect(reviewCard(7, 'got_it')).rejects.toThrow('offline');
    expect(notifyLearningAction).toHaveBeenCalledTimes(1);
  });
});
