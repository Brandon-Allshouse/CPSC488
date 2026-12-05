/**
 * 'smooth', or 'auto' for people who turned off motion in their OS settings. The CSS rule in
 * index.css only covers CSS scrolling; scrollTo/scrollBy calls from code need this.
 */
export function scrollBehavior(): ScrollBehavior {
  // jsdom and some old browsers have no matchMedia.
  if (typeof window.matchMedia !== 'function') return 'smooth';
  return window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth';
}

/**
 * True when someone turned off motion in their OS settings. For effects index.css can't switch off
 * on its own, like the flashcard's 3D turn, which is skipped (the side just changes) instead of
 * being sped up.
 */
export function prefersReducedMotion(): boolean {
  if (typeof window.matchMedia !== 'function') return false;
  return window.matchMedia('(prefers-reduced-motion: reduce)').matches;
}
