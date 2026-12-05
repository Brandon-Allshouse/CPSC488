// The Quick reads endpoint (see "Quick reads" in docs/api.md). Public, like the feed.

import { request } from './client';

/** Where Quick reads come from. Matches reading/Source.java on the backend. */
export type ReadingSourceId = 'wikipedia' | 'wikibooks' | 'wikiversity' | 'arxiv';

// Matches ReadingRepository.Reading on the backend. title and extract come from wikis anyone can
// edit and papers anyone can submit: only ever render them as plain text (normal JSX does this),
// never as HTML.
export interface Reading {
  /** The reading's own id; it stays the same when the reading is refreshed. */
  id: number;
  topicId: number;
  topicName: string;
  source: ReadingSourceId;
  /** "Wikibooks", as shown in the credit line */
  sourceName: string;
  title: string;
  /** A few sentences; paragraphs are separated by a blank line. */
  extract: string;
  /** The page or paper on the source's own site. */
  url: string;
  /** "CC BY-SA 4.0" or "CC0 1.0" */
  license: string;
  licenseUrl: string;
}

// The only links the backend builds, one pattern per source: the source's fixed site plus a
// checked id. Checking again here means a bug or a tampered response can't turn a card's link
// into a javascript: URL or send people to another site.
const SOURCE_URLS: Record<ReadingSourceId, RegExp> = {
  wikipedia: /^https:\/\/en\.wikipedia\.org\/\?curid=\d+$/,
  wikibooks: /^https:\/\/en\.wikibooks\.org\/\?curid=\d+$/,
  wikiversity: /^https:\/\/en\.wikiversity\.org\/\?curid=\d+$/,
  arxiv: /^https:\/\/arxiv\.org\/abs\/(\d{4}\.\d{4,5}|[a-z-]{2,20}(\.[A-Z]{2})?\/\d{7})$/,
};

// The only license links a card may show.
const LICENSE_URLS = new Set([
  'https://creativecommons.org/licenses/by-sa/4.0/',
  'https://creativecommons.org/publicdomain/zero/1.0/',
]);

/** True for one of the sources above. */
export function isReadingSource(source: unknown): source is ReadingSourceId {
  return typeof source === 'string' && Object.prototype.hasOwnProperty.call(SOURCE_URLS, source);
}

/**
 * True only for the links the backend builds for this source. Without a source, a link of any
 * of them.
 */
export function isArticleUrl(url: unknown, source?: unknown): url is string {
  if (typeof url !== 'string') return false;
  if (source === undefined) return Object.values(SOURCE_URLS).some((pattern) => pattern.test(url));
  return isReadingSource(source) && SOURCE_URLS[source].test(url);
}

/** True only for the two Creative Commons pages the backend links. */
export function isLicenseUrl(url: unknown): url is string {
  return typeof url === 'string' && LICENSE_URLS.has(url);
}

/**
 * Quick reads for these topics and their sub-topics, shuffled by `seed` (use the feed's, so a
 * visit keeps one order). Readings from an unknown source or with an unexpected link are dropped.
 */
export async function fetchReadings(topicIds: number[], seed: number): Promise<Reading[]> {
  const params = new URLSearchParams({ topics: topicIds.join(','), seed: String(seed) });
  const { readings } = await request<{ readings: Reading[] }>(`/api/readings?${params}`);
  return readings.filter((reading) => isArticleUrl(reading.url, reading.source) && isLicenseUrl(reading.licenseUrl));
}
