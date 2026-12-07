// The Quick reads endpoint (see "Quick reads" in docs/api.md). Public, like the feed.

import { request } from './client';

/** Where Quick reads come from. Matches reading/Source.java on the backend. */
export type ReadingSourceId = 'wikipedia' | 'wikibooks' | 'wikiversity' | 'arxiv' | 'openalex';

/**
 * A wiki page's lead picture: a freely licensed file on Wikimedia Commons, which the browser loads
 * from upload.wikimedia.org (the only outside image host the CSP allows besides YouTube's). The
 * credit the license asks for comes with it. Matches reading/WikiImage.java.
 */
export interface ReadingImage {
  /** https://upload.wikimedia.org/wikipedia/commons/... only (see isImageUrl) */
  url: string;
  /** The size to show it at, so the card keeps its space before the picture loads. */
  width: number;
  height: number;
  /** "CC BY-SA 4.0", "CC0", "Public domain" */
  license: string;
  /** Who made it, as plain text from Commons, or null when Commons doesn't say. */
  artist: string | null;
  /** The file's name on Commons ("Photosynthesis en.svg") */
  file: string;
  /** The file's page on Commons, with the full license and author details. */
  filePage: string;
}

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
  /** "CC BY-SA 4.0", "CC0 1.0", or for an OpenAlex work its own ("CC BY") */
  license: string;
  licenseUrl: string;
  /** The page's picture, or null (always null for arXiv and OpenAlex). */
  image?: ReadingImage | null;
  /** An OpenAlex work's authors to credit ("Ada Lovelace and others"); null for other sources. */
  authors?: string | null;
  /** An OpenAlex work's year, if known. */
  year?: number | null;
}

// The only links the backend builds, one pattern per source: the source's fixed site plus a
// checked id. Checking again here means a bug or a tampered response can't turn a card's link
// into a javascript: URL or send people to another site.
const SOURCE_URLS: Record<ReadingSourceId, RegExp> = {
  wikipedia: /^https:\/\/en\.wikipedia\.org\/\?curid=\d+$/,
  wikibooks: /^https:\/\/en\.wikibooks\.org\/\?curid=\d+$/,
  wikiversity: /^https:\/\/en\.wikiversity\.org\/\?curid=\d+$/,
  arxiv: /^https:\/\/arxiv\.org\/abs\/(\d{4}\.\d{4,5}|[a-z-]{2,20}(\.[A-Z]{2})?\/\d{7})$/,
  openalex: /^https:\/\/openalex\.org\/works\/W\d{1,12}$/,
};

// The only license links a card may show.
const LICENSE_URLS = new Set([
  'https://creativecommons.org/licenses/by-sa/4.0/',
  'https://creativecommons.org/publicdomain/zero/1.0/',
  'https://creativecommons.org/licenses/by/4.0/',
  'https://creativecommons.org/publicdomain/mark/1.0/',
]);

// A picture's address: Commons' upload server only, in the two shapes the backend writes
// (reading/WikiImage.URL): a thumbnail, or a small original. Each part is letters, digits, -._~
// or %XX, so nothing can add a query, another host or a path trick.
const SEGMENT = '[A-Za-z0-9._~%-]*\\.[A-Za-z]{3,4}';
const IMAGE_URL = new RegExp(
  `^https://upload\\.wikimedia\\.org/wikipedia/commons/(?:thumb/[0-9a-f]/[0-9a-f]{2}/${SEGMENT}/[0-9]{2,4}px-${SEGMENT}|[0-9a-f]/[0-9a-f]{2}/${SEGMENT})$`,
);
const FILE_PAGE = /^https:\/\/commons\.wikimedia\.org\/wiki\/File:[A-Za-z0-9._~%-]+$/;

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

/** True only for the Creative Commons pages the backend links. */
export function isLicenseUrl(url: unknown): url is string {
  return typeof url === 'string' && LICENSE_URLS.has(url);
}

/** True only for a picture on upload.wikimedia.org in a shape the backend writes. */
export function isImageUrl(url: unknown): url is string {
  return typeof url === 'string' && url.length <= 2000 && IMAGE_URL.test(url);
}

/** True only for a file's page on Wikimedia Commons, as the backend builds it from the file name. */
export function isFilePageUrl(url: unknown): url is string {
  return typeof url === 'string' && FILE_PAGE.test(url);
}

function isSide(value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 1 && value <= 4000;
}

/**
 * True for a picture the page may show: an upload.wikimedia.org address, a Commons file page
 * link, sensible sizes and its credit as text. Checked again here for the same reason as links.
 */
export function isSafeImage(image: unknown): image is ReadingImage {
  if (typeof image !== 'object' || image === null) return false;
  const picture = image as Partial<ReadingImage>;
  return (
    isImageUrl(picture.url) &&
    typeof picture.filePage === 'string' &&
    FILE_PAGE.test(picture.filePage) &&
    isSide(picture.width) &&
    isSide(picture.height) &&
    typeof picture.license === 'string' &&
    picture.license.length > 0 &&
    typeof picture.file === 'string' &&
    (picture.artist === null || picture.artist === undefined || typeof picture.artist === 'string')
  );
}

/** The item as it came, or with its picture taken away if the picture doesn't pass isSafeImage. */
export function withSafeImage<T extends { image?: ReadingImage | null }>(item: T): T {
  if (item.image === undefined || item.image === null || isSafeImage(item.image)) return item;
  return { ...item, image: null };
}

/**
 * Quick reads for these topics and their sub-topics, shuffled by `seed` (use the feed's, so a
 * visit keeps one order). Readings from an unknown source or with an unexpected link are dropped.
 */
export async function fetchReadings(topicIds: number[], seed: number): Promise<Reading[]> {
  const params = new URLSearchParams({ topics: topicIds.join(','), seed: String(seed) });
  const { readings } = await request<{ readings: Reading[] }>(`/api/readings?${params}`);
  return readings
    .filter((reading) => isArticleUrl(reading.url, reading.source) && isLicenseUrl(reading.licenseUrl))
    .map(withSafeImage);
}
