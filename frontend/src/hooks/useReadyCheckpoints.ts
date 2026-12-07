import { useEffect, useState } from 'react';
import { allTopics, fetchMastery, type TopicMastery } from '../api/mastery';

/**
 * The signed-in user's topics with a checkpoint ready (or open), for the feed's "Checkpoint ready"
 * cards. Asked for once per feed visit. Like Quick reads they're extra: guests and a failed request
 * just get none, with no error.
 */
export function useReadyCheckpoints(userId: number | null): TopicMastery[] {
  const [loaded, setLoaded] = useState<{ userId: number | null; topics: TopicMastery[] }>({ userId: null, topics: [] });

  useEffect(() => {
    if (userId === null) return;
    let cancelled = false;
    fetchMastery()
      .then((overview) => {
        if (cancelled) return;
        const ready = allTopics(overview).filter((topic) => topic.status === 'ready' || topic.status === 'open');
        setLoaded({ userId, topics: ready });
      })
      .catch(() => {
        // no checkpoint cards this visit; the feed works without them
      });
    return () => { cancelled = true; };
  }, [userId]);

  // Another account's topics never show, even for a moment after switching.
  return loaded.userId === userId ? loaded.topics : [];
}
