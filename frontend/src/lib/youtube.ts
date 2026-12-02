// YouTube addresses, kept in one place so the feed, Up next and Watch history all use the same
// hosts. If a host changes here, update the CSP in vite.config.ts too (img-src and frame-src).

// youtube-nocookie.com is YouTube's "privacy mode" player, which doesn't set tracking cookies
// until you hit play.
const EMBED_URL = 'https://www.youtube-nocookie.com/embed/';
const THUMBNAIL_URL = 'https://i.ytimg.com/vi/';
// The normal YouTube page. Opening it is a plain link, so it doesn't need a CSP entry.
const WATCH_URL = 'https://www.youtube.com/watch?v=';

// The backend only stores ids matching YouTube's format; encoding is a second safeguard.
const safeId = (youtubeId: string) => encodeURIComponent(youtubeId);

/** A video's thumbnail: 'mq' (320x180) for small lists, 'hq' (480x360) for the feed. */
export function thumbnailUrl(youtubeId: string, size: 'mq' | 'hq'): string {
  return `${THUMBNAIL_URL}${safeId(youtubeId)}/${size}default.jpg`;
}

/** The privacy-mode player, starting right away and suggesting only the same channel at the end. */
export function embedUrl(youtubeId: string): string {
  return `${EMBED_URL}${safeId(youtubeId)}?autoplay=1&rel=0`;
}

/** The video's page on youtube.com. */
export function watchUrl(youtubeId: string): string {
  return `${WATCH_URL}${safeId(youtubeId)}`;
}
