// Flashcards (see "Flashcards API" in docs/api.md): the shared sets the backend's LLM writes from a
// video or a Quick read, and each signed-in user's own deck with its Leitner review schedule.

import { request } from './client';

// Every front and back was written by an LLM: only ever render it as plain text (normal JSX does this).
export interface Flashcard {
  id: number;
  front: string;
  back: string;
  /** True when it's already in the signed-in user's deck. Always false for guests. */
  saved: boolean;
}

/** What the model read: a video's captions or description, or a Quick read's text. */
export type FlashcardSource = 'transcript' | 'description' | 'reading';

/**
 * pending: being written now, ask again in a few seconds. busy: lots of sets are waiting, ask again
 * in a minute. unavailable: the writer is off or couldn't do this one right now.
 */
export type FlashcardSet =
  | { status: 'ready'; signedIn: boolean; title: string; source: FlashcardSource; cards: Flashcard[] }
  | { status: 'pending' | 'busy' | 'unavailable'; signedIn: boolean };

/** One card in "My flashcards". dueAt is an ISO time; due is worked out by the server's clock. */
export interface DeckCard {
  id: number;
  front: string;
  back: string;
  /** The Leitner box, 1 to 5. */
  box: number;
  dueAt: string;
  due: boolean;
  source: FlashcardSource;
  /** The video's or reading's title (from YouTube or Wikipedia): plain text only. */
  title: string;
  youtubeId: string | null;
  readingId: number | null;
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

/** A video's flashcards. The first request for a video starts writing them. */
export function fetchVideoFlashcards(youtubeId: string): Promise<FlashcardSet> {
  return request<FlashcardSet>(`/api/videos/${encodeURIComponent(youtubeId)}/flashcards`);
}

/** A Quick read's flashcards, by its reading id (Reading.id). The first request starts writing them. */
export function fetchReadingFlashcards(readingId: number): Promise<FlashcardSet> {
  return request<FlashcardSet>(`/api/readings/${encodeURIComponent(String(readingId))}/flashcards`);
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
export function reviewCard(cardId: number, result: ReviewResult): Promise<{ box: number; dueAt: string }> {
  return request(`/api/me/flashcards/${encodeURIComponent(String(cardId))}/review`, {
    method: 'POST',
    body: JSON.stringify({ result }),
  });
}

/** Takes a card out of the deck. */
export function removeFromDeck(cardId: number): Promise<void> {
  return request<void>(`/api/me/flashcards/${encodeURIComponent(String(cardId))}`, { method: 'DELETE' });
}

/** A set as admins see it (GET /api/admin/flashcards), cards included so they can judge it. */
export interface AdminFlashcardSet {
  id: number;
  youtubeId: string | null;
  readingId: number | null;
  title: string;
  source: FlashcardSource;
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
