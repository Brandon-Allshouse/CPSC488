// The Quick reads endpoint (see "Quick reads" in docs/api.md). Public, like the feed.

import { request } from './client';

// Matches ReadingRepository.Reading on the backend. title and extract come from Wikipedia, which
// anyone can edit: only ever render them as plain text (normal JSX does this), never as HTML.
export interface Reading {
  topicId: number;
  topicName: string;
  title: string;
  /** A few sentences; paragraphs are separated by a blank line. */
  extract: string;
  /** The article on en.wikipedia.org. */
  url: string;
}

// The backend only ever builds links like this. Checking again here means a bug or a tampered
// response can't turn the card's link into a javascript: URL or send people to another site.
const ARTICLE_URL = /^https:\/\/en\.wikipedia\.org\/\?curid=\d+$/;

/** True only for the article links the backend builds. The admin page's Quick reads use it too. */
export function isArticleUrl(url: unknown): url is string {
  return typeof url === 'string' && ARTICLE_URL.test(url);
}

/**
 * Quick reads for these topics and their sub-topics, shuffled by `seed` (use the feed's, so a
 * visit keeps one order). Readings with an unexpected link are dropped.
 */
export async function fetchReadings(topicIds: number[], seed: number): Promise<Reading[]> {
  const params = new URLSearchParams({ topics: topicIds.join(','), seed: String(seed) });
  const { readings } = await request<{ readings: Reading[] }>(`/api/readings?${params}`);
  return readings.filter((reading) => isArticleUrl(reading.url));
}
