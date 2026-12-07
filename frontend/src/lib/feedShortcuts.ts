// The feed's keyboard shortcuts (FeedPage): which key does what, when a key press must be left
// alone, and doing an action on the card in view. Kept apart from FeedPage so the rules can be
// tested on their own, and so VideoCard only has to mark its buttons (data-shortcut) instead of
// taking new props.

export type FeedShortcut = 'next' | 'previous' | 'like' | 'dislike' | 'save' | 'quiz' | 'help';

// Letters are matched in lower case, so they still work with Caps Lock on.
const KEYS: Record<string, FeedShortcut> = {
  arrowdown: 'next',
  j: 'next',
  arrowup: 'previous',
  k: 'previous',
  l: 'like',
  d: 'dislike',
  s: 'save',
  q: 'quiz',
  '?': 'help',
};

/** The list the shortcuts dialog shows, in order: the keys to press and what they do. */
export const SHORTCUT_LIST: { keys: string[]; does: string }[] = [
  { keys: ['↓', 'J'], does: 'Next card' },
  { keys: ['↑', 'K'], does: 'Previous card' },
  { keys: ['L'], does: 'Like the video (press again to undo)' },
  { keys: ['D'], does: "Didn't like the video (press again to undo)" },
  { keys: ['S'], does: 'Save the video: opens the save menu' },
  { keys: ['Q'], does: 'Summarize and quiz me' },
  { keys: ['?'], does: 'Show these shortcuts' },
  { keys: ['Esc'], does: 'Close this list or a menu' },
];

// Places where a key press belongs to what has focus: typing, and anything open on top of the
// feed (a dialog like the save menu, a menu, the Profile menu, a list box).
const TYPING = 'input, textarea, select, [contenteditable]:not([contenteditable="false"]), [role="textbox"]';
const OPEN_ON_TOP = '[role="dialog"], [role="alertdialog"], [role="menu"], [role="listbox"], details[open]';

/** True when a key press here is someone typing, or is inside a dialog or menu. */
export function belongsToFocus(target: EventTarget | null): boolean {
  return target instanceof Element && target.closest(`${TYPING}, ${OPEN_ON_TOP}`) !== null;
}

/**
 * The shortcut a key press asks for, or null when it should be left alone: a modifier is held
 * (Shift only counts for "?", which needs it on most keyboards), the user is typing or inside an
 * open dialog or menu, a modal is open anywhere on the page, or something else already handled it.
 */
export function shortcutFor(event: KeyboardEvent, doc: Document = document): FeedShortcut | null {
  if (event.defaultPrevented || event.altKey || event.ctrlKey || event.metaKey || event.isComposing) return null;
  if (belongsToFocus(event.target) || doc.querySelector('[aria-modal="true"]')) return null;
  const key = event.key.toLowerCase();
  if (!Object.prototype.hasOwnProperty.call(KEYS, key)) return null;
  const shortcut = KEYS[key];
  if (event.shiftKey && shortcut !== 'help') return null;
  // Holding a letter down would flip a like back and forth; moving may repeat like it always has.
  if (event.repeat && shortcut !== 'next' && shortcut !== 'previous') return null;
  return shortcut;
}

/** What an action on a card did, for FeedPage to say in its status line (null: say nothing). */
export type ShortcutResult = string | null;

/** The message when the card in view isn't a video. */
export const VIDEOS_ONLY = 'That shortcut works on videos. Move to a video first.';
/** The same words the sidebar uses for guests: saving needs an account. */
export const LOG_IN_TO_SAVE = 'Log in to save videos.';

function button(card: Element, name: string): HTMLButtonElement | null {
  return card.querySelector<HTMLButtonElement>(`[data-shortcut="${name}"]`);
}

/**
 * Does a like, dislike, save or quiz shortcut on one feed card by pressing the card's own button,
 * so it's exactly what a click does (the same toggles, the same "saving..." lock, the same error
 * on the card). `signedIn` picks the guest message for saving, which only accounts can do.
 */
export function runOnCard(shortcut: 'like' | 'dislike' | 'save' | 'quiz', card: Element | undefined, signedIn: boolean): ShortcutResult {
  const isVideo = card !== undefined && card.querySelector('[data-shortcut="like"], .study-box') !== null;
  if (!card || !isVideo) return VIDEOS_ONLY;

  if (shortcut === 'like' || shortcut === 'dislike') {
    const thumb = button(card, shortcut);
    if (!thumb || thumb.disabled) return null;
    const undoing = thumb.getAttribute('aria-pressed') === 'true';
    thumb.click();
    if (shortcut === 'like') return undoing ? 'Took back your like.' : 'Liked.';
    return undoing ? "Took back your \"didn't like\"." : "Marked as didn't like.";
  }

  if (shortcut === 'save') {
    const save = button(card, 'save');
    if (!save) return signedIn ? null : LOG_IN_TO_SAVE;
    // Opens the save menu, which moves focus into it, so Space ticks a box and Esc closes it.
    save.click();
    return null;
  }

  // Q: start the summary and quiz, or go to it if it's already there.
  const box = card.querySelector<HTMLElement>('.study-box');
  if (!box) return VIDEOS_ONLY;
  const start = box.querySelector<HTMLButtonElement>('.study-start');
  if (start) {
    start.click();
    box.scrollIntoView?.({ block: 'nearest' });
    return 'Writing a summary and quiz.';
  }
  box.scrollIntoView?.({ block: 'nearest' });
  box.querySelector<HTMLElement>('button:not([disabled])')?.focus();
  return null;
}
