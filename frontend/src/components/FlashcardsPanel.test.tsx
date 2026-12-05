// @vitest-environment jsdom
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { addToDeck, fetchReadingFlashcards, fetchVideoFlashcards, type FlashcardSet, type FlashcardSource } from '../api/flashcards';
import FlashcardsPanel, { FLASHCARDS_GIVE_UP_MS, FLASHCARDS_POLL_MS } from './FlashcardsPanel';

vi.mock('../api/flashcards', () => ({ fetchVideoFlashcards: vi.fn(), fetchReadingFlashcards: vi.fn(), addToDeck: vi.fn() }));

const cards = [
  { id: 1, front: 'Photosynthesis', back: 'How plants make sugar from light.', saved: false },
  { id: 2, front: 'Chlorophyll', back: 'The green pigment in leaves.', saved: false },
  { id: 3, front: 'Stomata', back: 'Openings that let gases in and out.', saved: true },
];

function ready(signedIn: boolean, source: FlashcardSource = 'transcript'): FlashcardSet {
  return { status: 'ready', signedIn, title: 'Photosynthesis in 5 minutes', source, cards };
}

function renderVideo() {
  return render(<FlashcardsPanel source={{ kind: 'video', youtubeId: 'video000001' }} />);
}

async function open() {
  fireEvent.click(screen.getByRole('button', { name: 'Show flashcards' }));
  await screen.findByRole('button', { name: /Card 1 of 3/ });
}

beforeEach(() => vi.resetAllMocks());
afterEach(() => {
  cleanup();
  vi.useRealTimers();
});

describe('FlashcardsPanel', () => {
  it('waits for a click before asking the backend', () => {
    renderVideo();
    expect(screen.getByText(/Flashcards on the key terms in this video/)).toBeTruthy();
    expect(fetchVideoFlashcards).not.toHaveBeenCalled();
  });

  it('shows one card at a time and steps through them', async () => {
    vi.mocked(fetchVideoFlashcards).mockResolvedValue(ready(false));
    renderVideo();
    await open();
    expect(fetchVideoFlashcards).toHaveBeenCalledWith('video000001');
    expect(screen.getByRole('button', { name: 'Previous card' })).toHaveProperty('disabled', true);
    fireEvent.click(screen.getByRole('button', { name: /Front: Photosynthesis/ }));
    expect(screen.getByRole('button', { name: /Back: How plants make sugar/ })).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Next card' }));
    // a new card starts front side up
    expect(screen.getByRole('button', { name: /Card 2 of 3\. Front: Chlorophyll/ })).toBeTruthy();
    expect(screen.getByText(/from what the video says/)).toBeTruthy();
  });

  it('asks for a reading set by its topic id', async () => {
    vi.mocked(fetchReadingFlashcards).mockResolvedValue(ready(false, 'reading'));
    render(<FlashcardsPanel source={{ kind: 'reading', readingId: 12 }} />);
    await open();
    expect(fetchReadingFlashcards).toHaveBeenCalledWith(12);
    expect(screen.getByText(/from this reading/)).toBeTruthy();
  });

  it('lets guests flip cards but asks them to log in to save', async () => {
    vi.mocked(fetchVideoFlashcards).mockResolvedValue(ready(false));
    renderVideo();
    await open();
    expect(screen.getByText('Log in to save cards to My flashcards.')).toBeTruthy();
    expect(screen.queryByRole('button', { name: /Add all/ })).toBeNull();
  });

  it('adds the whole set, leaving out cards already saved', async () => {
    vi.mocked(fetchVideoFlashcards).mockResolvedValue(ready(true));
    vi.mocked(addToDeck).mockResolvedValue({ added: 2, total: 12 });
    renderVideo();
    await open();
    fireEvent.click(screen.getByRole('button', { name: 'Add all to my flashcards' }));
    expect(await screen.findByText('2 cards added to My flashcards (12 in all).')).toBeTruthy();
    expect(addToDeck).toHaveBeenCalledWith([1, 2]);
    expect(screen.getByRole('button', { name: 'All in My flashcards' })).toHaveProperty('disabled', true);
    expect(screen.getByRole('button', { name: 'This card is in My flashcards' })).toHaveProperty('disabled', true);
  });

  it('adds one card', async () => {
    vi.mocked(fetchVideoFlashcards).mockResolvedValue(ready(true));
    vi.mocked(addToDeck).mockResolvedValue({ added: 1, total: 1 });
    renderVideo();
    await open();
    fireEvent.click(screen.getByRole('button', { name: 'Add this card to My flashcards' }));
    expect(await screen.findByText('Card added to My flashcards (1 in all).')).toBeTruthy();
    expect(addToDeck).toHaveBeenCalledWith([1]);
  });

  it("shows the server's words when the deck is full", async () => {
    vi.mocked(fetchVideoFlashcards).mockResolvedValue(ready(true));
    vi.mocked(addToDeck).mockRejectedValue(new ApiError(409, 'Your flashcards are full (500 cards).'));
    renderVideo();
    await open();
    fireEvent.click(screen.getByRole('button', { name: 'Add all to my flashcards' }));
    expect((await screen.findByRole('alert')).textContent).toBe('Your flashcards are full (500 cards).');
  });

  it('loads the new set when an admin replaced the old one', async () => {
    vi.mocked(fetchVideoFlashcards).mockResolvedValue(ready(true));
    vi.mocked(addToDeck).mockRejectedValue(new ApiError(404, 'Those flashcards aren’t available any more.'));
    renderVideo();
    await open();
    fireEvent.click(screen.getByRole('button', { name: 'Add all to my flashcards' }));
    expect(await screen.findByText('These cards were replaced. Loading the new ones.')).toBeTruthy();
    expect(fetchVideoFlashcards).toHaveBeenCalledTimes(2);
  });

  it('says when the session ended instead of saving', async () => {
    vi.mocked(fetchVideoFlashcards).mockResolvedValue(ready(true));
    vi.mocked(addToDeck).mockRejectedValue(new ApiError(401, 'Not logged in.'));
    renderVideo();
    await open();
    fireEvent.click(screen.getByRole('button', { name: 'Add all to my flashcards' }));
    expect(await screen.findByText('Your session ended. Log in again to save cards.')).toBeTruthy();
  });

  it('polls while the set is written', async () => {
    vi.useFakeTimers();
    vi.mocked(fetchVideoFlashcards).mockResolvedValueOnce({ status: 'pending', signedIn: false }).mockResolvedValue(ready(false));
    renderVideo();
    await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Show flashcards' })); });
    expect(screen.getByText(/Writing flashcards/)).toBeTruthy();
    await act(async () => { await vi.advanceTimersByTimeAsync(FLASHCARDS_POLL_MS); });
    expect(screen.getByRole('button', { name: /Card 1 of 3/ })).toBeTruthy();
    expect(fetchVideoFlashcards).toHaveBeenCalledTimes(2);
  });

  it('gives up after a while and offers Try again', async () => {
    vi.useFakeTimers();
    vi.mocked(fetchVideoFlashcards).mockResolvedValue({ status: 'pending', signedIn: false });
    renderVideo();
    await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Show flashcards' })); });
    await act(async () => { await vi.advanceTimersByTimeAsync(FLASHCARDS_GIVE_UP_MS + 10_000); });
    expect(screen.getByText(/taking longer than usual/)).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Try again' })).toBeTruthy();
  });

  it('says when the writer is busy or off, and retries on request', async () => {
    vi.mocked(fetchVideoFlashcards).mockResolvedValueOnce({ status: 'busy', signedIn: false }).mockResolvedValueOnce({ status: 'unavailable', signedIn: false });
    renderVideo();
    fireEvent.click(screen.getByRole('button', { name: 'Show flashcards' }));
    expect(await screen.findByText(/Lots of flashcards are being written/)).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByText(/writer isn't running/)).toBeTruthy();
  });

  it("shows a rate limit in the server's words, and our own text when offline", async () => {
    vi.mocked(fetchVideoFlashcards).mockRejectedValueOnce(new ApiError(429, 'Too many requests. Wait a minute and try again.'))
      .mockRejectedValueOnce(new ApiError(0, 'offline'));
    renderVideo();
    fireEvent.click(screen.getByRole('button', { name: 'Show flashcards' }));
    expect(await screen.findByText('Too many requests. Wait a minute and try again.')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByText(/Couldn't load the flashcards/)).toBeTruthy();
  });
});
