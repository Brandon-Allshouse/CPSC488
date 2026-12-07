import { useEffect, useState } from 'react';
import { fetchQuickChecks, type QuickCheck } from '../api/quickChecks';

// One shared empty list, so the feed's memoized cards don't rebuild on every render.
const NONE: QuickCheck[] = [];

// What's loaded for one set of topics, seed and user.
interface Loaded {
  key: string;
  checks: QuickCheck[];
}

/**
 * Questions for the feed's Quick check cards: about the picked topics, in the feed seed's order.
 * One request per visit (20 questions cover 200 videos of scrolling). Like Quick reads they're
 * extra: if they can't be loaded, or none are written yet, the feed simply has no Quick check cards.
 *
 * @param userId changes when someone signs in or out, so a signed-in user's recently answered
 *   questions are left out
 */
export function useFeedQuickChecks(topicIds: number[], seed: number, userId: number | null): QuickCheck[] {
  const key = `${topicIds.join(',')}|${seed}|${userId ?? ''}`;
  const [loaded, setLoaded] = useState<Loaded>({ key: '', checks: NONE });

  useEffect(() => {
    if (topicIds.length === 0) return;
    let cancelled = false;
    fetchQuickChecks(topicIds, seed)
      .then((answer) => { if (!cancelled) setLoaded({ key, checks: answer.checks }); })
      // no Quick check cards this visit; the feed works without them
      .catch(() => { if (!cancelled) setLoaded({ key, checks: NONE }); });
    return () => { cancelled = true; };
  }, [key]);

  // Questions loaded for other topics, seed or user don't count.
  return loaded.key === key ? loaded.checks : NONE;
}
