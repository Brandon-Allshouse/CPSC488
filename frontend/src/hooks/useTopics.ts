import { useEffect, useState } from 'react';
import { fetchTopics, type Topic } from '../api/feed';

/**
 * Every topic, loaded once, for the sidebar's names and the tag on each video. null until loaded;
 * empty if loading failed, since only labels depend on it and the feed works fine without them.
 */
export function useTopics(): Topic[] | null {
  const [topics, setTopics] = useState<Topic[] | null>(null);
  // `cancelled` drops an answer that arrives after leaving.
  useEffect(() => {
    let cancelled = false;
    fetchTopics()
      .then((loaded) => {
        if (!cancelled) setTopics(loaded);
      })
      .catch(() => {
        if (!cancelled) setTopics([]);
      });
    return () => {
      cancelled = true;
    };
  }, []);
  return topics;
}
