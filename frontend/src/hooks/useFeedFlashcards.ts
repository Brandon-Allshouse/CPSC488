import { useEffect, useRef, useState } from 'react';
import { fetchFeedFlashcards, type FeedFlashcard } from '../api/flashcards';

/** A page of /api/flashcards holds this many cards (the backend's default and most). */
export const FLASHCARDS_PAGE_SIZE = 40;

// What's loaded for one set of topics, seed and user. nextPage is null once a page came back
// short (there's nothing more) or failed.
interface Loaded {
  key: string;
  cards: FeedFlashcard[];
  signedIn: boolean;
  nextPage: number | null;
}

/**
 * Flashcards for the feed's Flashcards cards: about the picked topics, in the feed seed's order,
 * one page at a time. A later page is only asked for once the feed needs more cards than it has
 * (`wanted`, from how far the feed has loaded) and the last page came back full. Like Quick reads
 * they're extra: if they can't be loaded the feed has no Flashcards cards, and no error.
 *
 * @param userId changes when someone signs in or out, so the "saved" marks are theirs
 */
export function useFeedFlashcards(topicIds: number[], seed: number, wanted: number, userId: number | null) {
  const key = `${topicIds.join(',')}|${seed}|${userId ?? ''}`;
  const [loaded, setLoaded] = useState<Loaded>({ key, cards: [], signedIn: false, nextPage: 0 });
  // The key and page being fetched right now, so a re-render doesn't ask twice.
  const inFlight = useRef<string | null>(null);
  // Loaded state for other topics, seed or user doesn't count: start again from page 0.
  const current = loaded.key === key ? loaded : { key, cards: [], signedIn: false, nextPage: 0 };

  useEffect(() => {
    const page = current.nextPage;
    if (topicIds.length === 0 || page === null) return;
    if (page > 0 && current.cards.length >= wanted) return;
    const request = `${key}#${page}`;
    if (inFlight.current === request) return;
    inFlight.current = request;
    let cancelled = false;
    fetchFeedFlashcards(topicIds, seed, page)
      .then((answer) => {
        if (cancelled) return;
        const seen = new Set(current.cards.map((card) => card.id));
        setLoaded({
          key,
          cards: [...current.cards, ...answer.cards.filter((card) => !seen.has(card.id))],
          signedIn: answer.signedIn,
          nextPage: answer.cards.length < FLASHCARDS_PAGE_SIZE ? null : page + 1,
        });
      })
      .catch(() => {
        // no more Flashcards cards this visit; the feed works without them
        if (!cancelled) setLoaded({ ...current, nextPage: null });
      });
    return () => {
      cancelled = true;
      if (inFlight.current === request) inFlight.current = null;
    };
  }, [key, current.nextPage, current.cards.length >= wanted]);

  return { cards: current.cards, signedIn: current.signedIn };
}
