import { useEffect, useState } from 'react';
import { fetchReadings, type Reading } from '../api/readings';

/**
 * Quick reads (openings from Wikipedia, Wikibooks and Wikiversity, and arXiv abstracts) for the picked topics, in the feed seed's order. They're extra:
 * if they can't be loaded the feed is just videos, with no error shown.
 */
export function useReadings(topicIds: number[], seed: number): Reading[] {
  const [readings, setReadings] = useState<Reading[]>([]);
  const topicKey = topicIds.join(',');
  useEffect(() => {
    if (topicIds.length === 0) return;
    let cancelled = false;
    fetchReadings(topicIds, seed)
      .then((loaded) => {
        if (!cancelled) setReadings(loaded);
      })
      .catch(() => undefined);
    return () => {
      cancelled = true;
    };
    // topicKey stands in for topicIds, which can be a new array with the same ids
  }, [topicKey, seed]);
  return readings;
}
