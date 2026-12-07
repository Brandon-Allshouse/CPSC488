// Flashcards (see "Flashcards API" in docs/api.md): the cards the backend's LLM writes from Quick
// reads, shown in the feed, and each signed-in user's own deck with its Leitner review schedule.

import { request } from './client';
import { notifyLearningAction } from '../lib/learningActions';
import { isArticleUrl, isLicenseUrl, withSafeImage, type ReadingImage, type ReadingSourceId } from './readings';

// Every front and back was written by an LLM, and titles come from wikis and papers: only ever
// render them as plain text (normal JSX does this).

/** A card for the feed's Flashcards cards, with the Quick read it was written from. */
export interface FeedFlashcard {
  id: number;
  front: string;
  back: string;
  topicId: number;
  topicName: string;
  source: ReadingSourceId;
  /** "Wikibooks", as shown in the credit line */
  sourceName: string;
  /** "CC BY-SA 4.0" or "CC0 1.0" */
  license: string;
  licenseUrl: string;
  /** The page or paper the cards were written from. */
  title: string;
  url: string;
  /** That reading's picture with its credit, or null. */
  image?: ReadingImage | null;
  /** True when it's already in the signed-in user's deck. Always false for guests. */
  saved: boolean;
}

/** GET /api/flashcards: one page of cards, and whether the caller can save them. */
export interface FeedFlashcards {
  signedIn: boolean;
  cards: FeedFlashcard[];
}

/** One card in "My flashcards". dueAt is an ISO time; due is worked out by the server's clock. */
export interface DeckCard {
  id: number;
  front: string;
  back: string;
  /** The Leitner box, 1 to 5. */
  box: number;
  dueAt: string;
  due: boolean;
  /** The Quick read's title when the cards were written (from a wiki or a paper): plain text only. */
  title: string;
  topicName: string;
  source: ReadingSourceId;
  sourceName: string;
  readingId: number;
}

export interface Deck {
  total: number;
  due: number;
  /** The most cards a deck can hold. */
  max: number;
  /** How many cards are in boxes 1 to 5. */
  boxes: number[];
  /** When the next card that isn't due yet comes due, or null. */
  nextDueAt: string | null;
  /** Due cards first, soonest first. */
  cards: DeckCard[];
}

/** How a review went. */
export type ReviewResult = 'got_it' | 'still_learning';

/**
 * Cards about these topics and their sub-topics, shuffled by `seed` (use the feed's, so a visit
 * keeps one order; the same seed pages through the same order without repeats). Cards from an
 * unknown source or with an unexpected link are dropped, like Quick reads.
 */
export async function fetchFeedFlashcards(topicIds: number[], seed: number, page = 0): Promise<FeedFlashcards> {
  const params = new URLSearchParams({ topics: topicIds.join(','), seed: String(seed), page: String(page) });
  const body = await request<FeedFlashcards>(`/api/flashcards?${params}`);
  return {
    signedIn: body.signedIn === true,
    cards: body.cards
      .filter((card) => isArticleUrl(card.url, card.source) && isLicenseUrl(card.licenseUrl))
      .map(withSafeImage),
  };
}

/** The signed-in user's deck. */
export function fetchDeck(): Promise<Deck> {
  return request<Deck>('/api/me/flashcards');
}

/** Adds cards (at most 10, one set) to the deck. Cards already there are left as they are. */
export function addToDeck(cardIds: number[]): Promise<{ added: number; total: number }> {
  return request('/api/me/flashcards', { method: 'POST', body: JSON.stringify({ cardIds }) });
}

/** Records a review of a due card; the server moves it between boxes and says when it's due next. */
export async function reviewCard(cardId: number, result: ReviewResult): Promise<{ box: number; dueAt: string }> {
  const reviewed = await request<{ box: number; dueAt: string }>(`/api/me/flashcards/${encodeURIComponent(String(cardId))}/review`, {
    method: 'POST',
    body: JSON.stringify({ result }),
  });
  notifyLearningAction();
  return reviewed;
}

/** Takes a card out of the deck. */
export function removeFromDeck(cardId: number): Promise<void> {
  return request<void>(`/api/me/flashcards/${encodeURIComponent(String(cardId))}`, { method: 'DELETE' });
}

/** A set as admins see it (GET /api/admin/flashcards), cards included so they can judge it. */
export interface AdminFlashcardSet {
  id: number;
  readingId: number;
  title: string;
  topic: string;
  /** "Wikibooks" */
  sourceName: string;
  model: string;
  createdAt: string;
  /** How many people have any of its cards in their deck. */
  savedBy: number;
  cards: { id: number; front: string; back: string }[];
}

/** The newest flashcard sets whose title matches the search (admins only). */
export async function fetchAdminFlashcardSets(search: string): Promise<AdminFlashcardSet[]> {
  const query = search.trim() ? `?q=${encodeURIComponent(search.trim())}` : '';
  const data = await request<{ sets: AdminFlashcardSet[] }>(`/api/admin/flashcards${query}`);
  return data.sets;
}

/** Deletes a set (and everyone's saved copies of its cards) so it's written again when next opened. */
export function rewriteFlashcardSet(setId: number, reason: string): Promise<void> {
  return request<void>(`/api/admin/flashcards/${encodeURIComponent(String(setId))}/rewrite`, {
    method: 'POST',
    body: JSON.stringify({ reason }),
  });
}
