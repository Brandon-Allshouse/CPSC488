// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { addToDeck, reviewCard, type FeedFlashcard } from '../api/flashcards';
import type { ReadingImage } from '../api/readings';
import FlashcardFeedCard, { flashcardCardId } from './FlashcardFeedCard';

vi.mock('../api/flashcards', () => ({ addToDeck: vi.fn(), reviewCard: vi.fn() }));

function card(id: number, extra: Partial<FeedFlashcard> = {}): FeedFlashcard {
  return {
    id,
    front: `Term ${id}`,
    back: `Meaning ${id}.`,
    topicId: 3,
    topicName: 'Biology',
    source: 'wikibooks',
    sourceName: 'Wikibooks',
    license: 'CC BY-SA 4.0',
    licenseUrl: 'https://creativecommons.org/licenses/by-sa/4.0/',
    title: 'Cell biology',
    url: 'https://en.wikibooks.org/?curid=12',
    saved: false,
    ...extra,
  };
}

const cards = [card(1), card(2), card(3, { saved: true, topicName: 'Chemistry' })];

const picture: ReadingImage = {
  url: 'https://upload.wikimedia.org/wikipedia/commons/thumb/5/55/Photosynthesis_en.svg/960px-Photosynthesis_en.svg.png',
  width: 640,
  height: 640,
  license: 'CC BY-SA 4.0',
  artist: 'At09kg',
  file: 'Photosynthesis en.svg',
  filePage: 'https://commons.wikimedia.org/wiki/File:Photosynthesis_en.svg',
};

beforeEach(() => vi.resetAllMocks());
afterEach(cleanup);

describe('FlashcardFeedCard', () => {
  it('shows the first card with its topic and credits the source and license', () => {
    render(<FlashcardFeedCard cards={cards} signedIn={false} />);
    expect(screen.getByRole('article', { name: 'Flashcards' }).id).toBe(flashcardCardId(cards));
    expect(screen.getByRole('button', { name: /Card 1 of 3\. Front: Term 1/ })).toBeTruthy();
    expect(screen.getByText('Biology')).toBeTruthy();
    const page = screen.getByRole('link', { name: /Cell biology/ });
    expect(page.getAttribute('href')).toBe('https://en.wikibooks.org/?curid=12');
    expect(page.getAttribute('target')).toBe('_blank');
    expect(page.getAttribute('rel')).toContain('noopener');
    expect(screen.getByRole('link', { name: 'CC BY-SA 4.0' }).getAttribute('href')).toBe(cards[0].licenseUrl);
    expect(screen.getByText(/on Wikibooks/)).toBeTruthy();
  });

  it('shows the picture of the reading a card came from, with its credit', () => {
    render(<FlashcardFeedCard cards={[card(1, { image: picture }), card(2)]} signedIn={false} />);
    const img = screen.getByRole('img', { name: 'Cell biology' });
    expect(img.getAttribute('src')).toBe(picture.url);
    expect(img.getAttribute('referrerpolicy')).toBe('no-referrer');
    expect(img.getAttribute('loading')).toBe('lazy');
    expect(screen.getByRole('link', { name: /Wikimedia Commons/ }).getAttribute('href')).toBe(picture.filePage);
    // the next card's reading has no picture
    fireEvent.click(screen.getByRole('button', { name: 'Next card' }));
    expect(screen.queryByRole('img')).toBeNull();
  });

  it('hides a picture that fails to load', () => {
    render(<FlashcardFeedCard cards={[card(1, { image: picture })]} signedIn={false} />);
    fireEvent.error(screen.getByRole('img'));
    expect(screen.queryByRole('img')).toBeNull();
    expect(screen.queryByText(/Wikimedia Commons/)).toBeNull();
    expect(screen.getByRole('button', { name: /Front: Term 1/ })).toBeTruthy();
  });

  it('flips a card and steps through them, each starting front side up', () => {
    render(<FlashcardFeedCard cards={cards} signedIn={false} />);
    expect(screen.getByRole('button', { name: 'Previous card' })).toHaveProperty('disabled', true);
    fireEvent.click(screen.getByRole('button', { name: /Front: Term 1/ }));
    expect(screen.getByRole('button', { name: /Back: Meaning 1\./ })).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Next card' }));
    expect(screen.getByRole('button', { name: /Card 2 of 3\. Front: Term 2/ })).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Next card' }));
    expect(screen.getByText('Chemistry')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Next card' })).toHaveProperty('disabled', true);
  });

  it('asks guests to log in instead of offering to mark cards', () => {
    render(<FlashcardFeedCard cards={cards} signedIn={false} />);
    fireEvent.click(screen.getByRole('button', { name: /Front: Term 1/ }));
    expect(screen.getByText('Log in to keep track of the cards you know.')).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Got it' })).toBeNull();
  });

  it('only offers Got it and Still learning once the card is flipped', () => {
    render(<FlashcardFeedCard cards={cards} signedIn />);
    expect(screen.getByText('Think of the answer, then flip the card.')).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Got it' })).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: /Front: Term 1/ }));
    expect(screen.getByRole('button', { name: 'Got it' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Still learning' })).toBeTruthy();
    // the next card starts front side up, so the buttons hide again
    fireEvent.click(screen.getByRole('button', { name: 'Next card' }));
    expect(screen.queryByRole('button', { name: 'Got it' })).toBeNull();
  });

  it('Got it adds a new card to My flashcards and reviews it, with no separate add step', async () => {
    vi.mocked(addToDeck).mockResolvedValue({ added: 1, total: 12 });
    vi.mocked(reviewCard).mockResolvedValue({ box: 2, dueAt: '2026-12-12T10:00:00Z' });
    render(<FlashcardFeedCard cards={cards} signedIn />);
    fireEvent.click(screen.getByRole('button', { name: /Front: Term 1/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Got it' }));
    expect(await screen.findByText(/^Got it\. Box 2 of 5, back in My flashcards on /)).toBeTruthy();
    expect(addToDeck).toHaveBeenCalledWith([1]);
    expect(reviewCard).toHaveBeenCalledWith(1, 'got_it');
    expect(vi.mocked(addToDeck).mock.invocationCallOrder[0]).toBeLessThan(vi.mocked(reviewCard).mock.invocationCallOrder[0]);
    expect(screen.queryByRole('button', { name: 'Got it' })).toBeNull();
    expect(screen.getByText('In My flashcards')).toBeTruthy();
  });

  it('Still learning on a card already in the deck only reviews it', async () => {
    vi.mocked(reviewCard).mockResolvedValue({ box: 1, dueAt: '2026-12-11T10:00:00Z' });
    render(<FlashcardFeedCard cards={[cards[2]]} signedIn />);
    fireEvent.click(screen.getByRole('button', { name: /Front: Term 3/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Still learning' }));
    expect(await screen.findByText(/^Still learning\. Back to box 1, due again on /)).toBeTruthy();
    expect(addToDeck).not.toHaveBeenCalled();
    expect(reviewCard).toHaveBeenCalledWith(3, 'still_learning');
  });

  it('says so when a card already in the deck is not due yet', async () => {
    vi.mocked(reviewCard).mockRejectedValue(new ApiError(409, 'That card is not due yet.'));
    render(<FlashcardFeedCard cards={[cards[2]]} signedIn />);
    fireEvent.click(screen.getByRole('button', { name: /Front: Term 3/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Got it' }));
    expect(await screen.findByText('Already in My flashcards. It comes back there when it is due.')).toBeTruthy();
    expect(screen.queryByRole('alert')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Got it' })).toBeNull();
  });

  it("shows the server's words when marking fails", async () => {
    vi.mocked(addToDeck).mockRejectedValueOnce(new ApiError(409, 'Your flashcards are full (500 cards).'))
      .mockRejectedValueOnce(new ApiError(401, 'Not logged in.'))
      .mockRejectedValueOnce(new ApiError(404, 'Gone.'));
    render(<FlashcardFeedCard cards={cards} signedIn />);
    fireEvent.click(screen.getByRole('button', { name: /Front: Term 1/ }));
    const gotIt = screen.getByRole('button', { name: 'Got it' });
    fireEvent.click(gotIt);
    expect((await screen.findByRole('alert')).textContent).toBe('Your flashcards are full (500 cards).');
    fireEvent.click(gotIt);
    expect(await screen.findByText('Your session ended. Log in again to mark cards.')).toBeTruthy();
    fireEvent.click(gotIt);
    expect(await screen.findByText('This card was replaced. Scroll on for more.')).toBeTruthy();
    expect(reviewCard).not.toHaveBeenCalled();
  });

  it('shows model text as plain text, never as HTML', () => {
    render(<FlashcardFeedCard cards={[card(9, { front: '<img src=x onerror=alert(1)>' })]} signedIn={false} />);
    expect(document.querySelector('img')).toBeNull();
    expect(screen.getAllByText('<img src=x onerror=alert(1)>').length).toBeGreaterThan(0);
  });
});
