/**
 * 'smooth', or 'auto' for people who turned off motion in their OS settings. The CSS rule in
 * index.css only covers CSS scrolling; scrollTo/scrollBy calls from code need this.
 */
export function scrollBehavior(): ScrollBehavior {
  // jsdom and some old browsers have no matchMedia.
  if (typeof window.matchMedia !== 'function') return 'smooth';
  return window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth';
}
