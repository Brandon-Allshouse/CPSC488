// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { fetchDeck, removeFromDeck, reviewCard, type Deck, type DeckCard } from '../api/flashcards';
import FlashcardStudyPanel, { dueLabel } from './FlashcardStudyPanel';

vi.mock('../api/flashcards', () => ({ fetchDeck: vi.fn(), reviewCard: vi.fn(), removeFromDeck: vi.fn() }));

function card(id: number, front: string, due: boolean, box = 1): DeckCard {
  return {
    id,
    front,
    back: `Meaning of ${front}.`,
    box,
    dueAt: due ? '2026-12-01T00:00:00Z' : '2026-12-20T00:00:00Z',
    due,
    title: 'Photosynthesis',
    topicName: 'Biology',
    source: 'wikibooks',
    sourceName: 'Wikibooks',
    readingId: 7,
  };
}

function deck(cards: DeckCard[]): Deck {
  return {
    total: cards.length,
    due: cards.filter((c) => c.due).length,
    max: 500,
    boxes: [0, 0, 0, 0, 0],
    nextDueAt: null,
    cards,
  };
}

const onSessionExpired = vi.fn();

function renderPanel() {
  return render(<FlashcardStudyPanel onSessionExpired={onSessionExpired} />);
}

beforeEach(() => vi.resetAllMocks());
afterEach(cleanup);

describe('FlashcardStudyPanel', () => {
  it('says how to get cards when the deck is empty', async () => {
    vi.mocked(fetchDeck).mockResolvedValue(deck([]));
    renderPanel();
    expect(await screen.findByText(/No flashcards yet/)).toBeTruthy();
  });

  it('studies the due cards: flip, then Got it or Still learning', async () => {
    vi.mocked(fetchDeck).mockResolvedValue(deck([card(1, 'Chlorophyll', true), card(2, 'Stomata', true), card(3, 'Glucose', false, 5)]));
    vi.mocked(reviewCard).mockResolvedValueOnce({ box: 2, dueAt: '2026-12-06T00:00:00Z' }).mockResolvedValueOnce({ box: 1, dueAt: '2026-12-05T00:00:00Z' });
    renderPanel();
    expect(await screen.findByText(/Card 1 of 2 · box 1 of 5/)).toBeTruthy();
    const totals = screen.getByLabelText('Flashcard totals');
    expect(within(totals).getByText('Due now').nextSibling?.textContent).toBe('2');
    expect(within(totals).getByText('In box 5').nextSibling?.textContent).toBe('1');
    // the answer buttons only come once the card is turned over
    expect(screen.queryByRole('button', { name: 'Got it' })).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: /Front: Chlorophyll/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Got it' }));
    expect(await screen.findByText(/Card 2 of 2/)).toBeTruthy();
    expect(reviewCard).toHaveBeenCalledWith(1, 'got_it');
    fireEvent.click(screen.getByRole('button', { name: /Front: Stomata/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Still learning' }));
    expect(await screen.findByText('Done for now.')).toBeTruthy();
    expect(reviewCard).toHaveBeenCalledWith(2, 'still_learning');
    expect(screen.getByText(/You reviewed 2 cards: 1 got it, 1 still learning/)).toBeTruthy();
    expect(within(totals).getByText('Due now').nextSibling?.textContent).toBe('0');
  });

  it('says nothing is due and when the next review is', async () => {
    vi.mocked(fetchDeck).mockResolvedValue(deck([card(3, 'Glucose', false, 2)]));
    renderPanel();
    expect(await screen.findByText('Nothing is due right now.')).toBeTruthy();
    expect(screen.getByText(/Next review:/)).toBeTruthy();
  });

  it('skips a card another tab already reviewed', async () => {
    vi.mocked(fetchDeck).mockResolvedValue(deck([card(1, 'Chlorophyll', true), card(2, 'Stomata', true)]));
    vi.mocked(reviewCard).mockRejectedValue(new ApiError(409, "That card isn't due yet."));
    renderPanel();
    fireEvent.click(await screen.findByRole('button', { name: /Front: Chlorophyll/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Got it' }));
    expect(await screen.findByText(/Card 2 of 2/)).toBeTruthy();
  });

  it('keeps the card on screen and says so when a review fails', async () => {
    vi.mocked(fetchDeck).mockResolvedValue(deck([card(1, 'Chlorophyll', true)]));
    vi.mocked(reviewCard).mockRejectedValue(new ApiError(429, "You're making changes very fast."));
    renderPanel();
    fireEvent.click(await screen.findByRole('button', { name: /Front: Chlorophyll/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Got it' }));
    expect((await screen.findByRole('alert')).textContent).toBe("You're making changes very fast.");
    expect(screen.getByText(/Card 1 of 1/)).toBeTruthy();
  });

  it('removes a card from the deck and the session', async () => {
    vi.mocked(fetchDeck).mockResolvedValue(deck([card(1, 'Chlorophyll', true), card(2, 'Stomata', true)]));
    vi.mocked(removeFromDeck).mockResolvedValue(undefined);
    renderPanel();
    fireEvent.click(await screen.findByRole('button', { name: 'Remove the card "Chlorophyll" from My flashcards' }));
    expect(await screen.findByText(/Card 1 of 1/)).toBeTruthy();
    expect(removeFromDeck).toHaveBeenCalledWith(1);
    expect(screen.queryByRole('button', { name: 'Remove the card "Chlorophyll" from My flashcards' })).toBeNull();
  });

  it('shows an error with Try again when the deck will not load', async () => {
    vi.mocked(fetchDeck).mockRejectedValueOnce(new ApiError(0, "Couldn't reach BrainFeed.")).mockResolvedValue(deck([]));
    renderPanel();
    expect((await screen.findByRole('alert')).textContent).toContain("Couldn't reach BrainFeed.");
    fireEvent.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByText(/No flashcards yet/)).toBeTruthy();
  });

  it('sends people whose session ended back to log in', async () => {
    vi.mocked(fetchDeck).mockRejectedValue(new ApiError(401, 'Not logged in.'));
    renderPanel();
    await vi.waitFor(() => expect(onSessionExpired).toHaveBeenCalledOnce());
  });

  it('labels a due card Now and a later one by its date', () => {
    expect(dueLabel({ due: true, dueAt: '2026-12-01T00:00:00Z' })).toBe('Now');
    expect(dueLabel({ due: false, dueAt: '2026-12-20T12:00:00Z' })).toBe(new Date('2026-12-20T12:00:00Z').toLocaleDateString());
  });
});
