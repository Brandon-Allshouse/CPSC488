// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError, request } from './client';
import {
  addToDeck,
  fetchAdminFlashcardSets,
  fetchDeck,
  fetchReadingFlashcards,
  fetchVideoFlashcards,
  removeFromDeck,
  reviewCard,
  rewriteFlashcardSet,
} from './flashcards';

vi.mock('./client', async (load) => ({ ...await load<typeof import('./client')>(), request: vi.fn() }));
beforeEach(() => vi.resetAllMocks());

describe('flashcards API', () => {
  it('asks for a video set and a reading set by their ids', async () => {
    vi.mocked(request).mockResolvedValue({ status: 'pending', signedIn: false });
    await expect(fetchVideoFlashcards('video000001')).resolves.toEqual({ status: 'pending', signedIn: false });
    expect(request).toHaveBeenCalledWith('/api/videos/video000001/flashcards');
    await fetchReadingFlashcards(12);
    expect(request).toHaveBeenCalledWith('/api/readings/12/flashcards');
  });

  it('encodes the video id so it stays one path segment', async () => {
    await fetchVideoFlashcards('bad/id?x');
    expect(request).toHaveBeenCalledWith('/api/videos/bad%2Fid%3Fx/flashcards');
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
