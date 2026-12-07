import type { VideoLength } from '../api/feed';

// The feed's length filter (Any / Shorts / Long), remembered in this browser only, like the theme.

const STORAGE_KEY = 'brainfeed-feed-length';

/** The choices in the order the control shows them, with their labels and a plain hint. */
export const LENGTH_OPTIONS: { value: VideoLength; label: string; hint: string }[] = [
  { value: 'any', label: 'Any', hint: 'Videos of any length' },
  { value: 'short', label: 'Shorts', hint: 'Videos up to a minute long' },
  { value: 'long', label: 'Long', hint: 'Videos over a minute long' },
];

// Storage can be edited by hand, so only the three real values are believed.
function isLength(value: unknown): value is VideoLength {
  return value === 'any' || value === 'short' || value === 'long';
}

/** The length picked last time on this browser, or any if none (or storage is blocked or tampered with). */
export function loadFeedLength(): VideoLength {
  try {
    const stored = localStorage.getItem(STORAGE_KEY);
    return isLength(stored) ? stored : 'any';
  } catch {
    return 'any';
  }
}

/** Remembers the choice for next time. Private windows can block storage; the filter still works until reload. */
export function saveFeedLength(length: VideoLength) {
  try {
    localStorage.setItem(STORAGE_KEY, length);
  } catch {
    // nothing to do: the choice just isn't remembered
  }
}
