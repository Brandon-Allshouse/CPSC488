// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest';
import { belongsToFocus, LOG_IN_TO_SAVE, runOnCard, shortcutFor, VIDEOS_ONLY } from './feedShortcuts';

afterEach(() => {
  document.body.innerHTML = '';
});

// A key press on `target` (the page itself by default), as the browser would send it.
function keyDown(key: string, options: KeyboardEventInit = {}, target: Element = document.body) {
  const event = new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true, ...options });
  Object.defineProperty(event, 'target', { value: target });
  return event;
}

function add(html: string) {
  const holder = document.createElement('div');
  holder.innerHTML = html;
  document.body.appendChild(holder);
  return holder;
}

describe('shortcutFor', () => {
  it('maps each key to its shortcut', () => {
    expect(['ArrowDown', 'j', 'ArrowUp', 'k', 'l', 'd', 's', 'q'].map((key) => shortcutFor(keyDown(key))))
      .toEqual(['next', 'next', 'previous', 'previous', 'like', 'dislike', 'save', 'quiz']);
    // "?" needs Shift on most keyboards, so Shift is fine there
    expect(shortcutFor(keyDown('?', { shiftKey: true }))).toBe('help');
    // Caps Lock on
    expect(shortcutFor(keyDown('L'))).toBe('like');
  });

  it('leaves other keys alone', () => {
    for (const key of ['x', 'Enter', ' ', 'Escape', 'Tab', 'constructor', 'toString', '']) {
      expect(shortcutFor(keyDown(key))).toBeNull();
    }
  });

  it('never fires with Ctrl, Alt or Meta, or with Shift on anything but "?"', () => {
    for (const modifier of ['ctrlKey', 'altKey', 'metaKey'] as const) {
      expect(shortcutFor(keyDown('l', { [modifier]: true }))).toBeNull();
      expect(shortcutFor(keyDown('?', { [modifier]: true, shiftKey: true }))).toBeNull();
    }
    expect(shortcutFor(keyDown('L', { shiftKey: true }))).toBeNull();
    expect(shortcutFor(keyDown('ArrowDown', { shiftKey: true }))).toBeNull();
  });

  it('never fires while typing', () => {
    const holder = add(`
      <input id="text"><textarea id="area"></textarea><select id="pick"></select>
      <div id="rich" contenteditable="true"><span id="inside">x</span></div>
      <div id="box" role="textbox"></div>
      <div id="plain" contenteditable="false"></div>`);
    for (const id of ['text', 'area', 'pick', 'rich', 'inside', 'box']) {
      const field = holder.querySelector(`#${id}`)!;
      expect(belongsToFocus(field)).toBe(true);
      expect(shortcutFor(keyDown('l', {}, field))).toBeNull();
      expect(shortcutFor(keyDown('j', {}, field))).toBeNull();
    }
    expect(shortcutFor(keyDown('l', {}, holder.querySelector('#plain')!))).toBe('like');
  });

  it('never fires inside an open dialog or menu, or while a modal is open anywhere', () => {
    const holder = add(`
      <div role="dialog"><button id="in-dialog">Close</button></div>
      <ul role="menu"><li><button id="in-menu">Item</button></li></ul>
      <details open><summary id="in-details">Profile</summary></details>
      <button id="outside">Play</button>`);
    for (const id of ['in-dialog', 'in-menu', 'in-details']) {
      expect(shortcutFor(keyDown('l', {}, holder.querySelector(`#${id}`)!))).toBeNull();
    }
    const outside = holder.querySelector('#outside')!;
    expect(shortcutFor(keyDown('l', {}, outside))).toBe('like');
    holder.querySelector('[role="dialog"]')!.setAttribute('aria-modal', 'true');
    expect(shortcutFor(keyDown('l', {}, outside))).toBeNull();
    expect(shortcutFor(keyDown('j', {}, outside))).toBeNull();
  });

  it('skips a key someone else already handled, and held-down toggles', () => {
    const handled = keyDown('l');
    handled.preventDefault();
    expect(shortcutFor(handled)).toBeNull();
    expect(shortcutFor(keyDown('l', { repeat: true }))).toBeNull();
    expect(shortcutFor(keyDown('q', { repeat: true }))).toBeNull();
    // holding an arrow keeps moving, like it always has
    expect(shortcutFor(keyDown('ArrowDown', { repeat: true }))).toBe('next');
  });
});

// A video card as VideoCard draws it, with just the parts the shortcuts use.
function videoCard({ liked = false, save = true, started = false } = {}) {
  return add(`
    <article class="video-card">
      <button data-shortcut="like" aria-pressed="${liked}">Like</button>
      <button data-shortcut="dislike" aria-pressed="false">Dislike</button>
      ${save ? '<button data-shortcut="save">Save</button>' : ''}
      <div class="study-box">${started ? '<button id="option">Sunlight</button>' : '<button class="study-start">Summarize and quiz me</button>'}</div>
    </article>`).firstElementChild!;
}

describe('runOnCard', () => {
  it('presses the like and dislike buttons and says what happened', () => {
    const card = videoCard();
    const like = vi.fn();
    const dislike = vi.fn();
    card.querySelector('[data-shortcut="like"]')!.addEventListener('click', like);
    card.querySelector('[data-shortcut="dislike"]')!.addEventListener('click', dislike);
    expect(runOnCard('like', card, true)).toBe('Liked.');
    expect(runOnCard('dislike', card, false)).toBe("Marked as didn't like.");
    expect(like).toHaveBeenCalledOnce();
    expect(dislike).toHaveBeenCalledOnce();
    expect(runOnCard('like', videoCard({ liked: true }), true)).toBe('Took back your like.');
  });

  it('does nothing while the thumbs are saving', () => {
    const card = videoCard();
    const like = card.querySelector<HTMLButtonElement>('[data-shortcut="like"]')!;
    const clicked = vi.fn();
    like.addEventListener('click', clicked);
    like.disabled = true;
    expect(runOnCard('like', card, true)).toBeNull();
    expect(clicked).not.toHaveBeenCalled();
  });

  it('opens the save menu, or tells a guest to log in', () => {
    const card = videoCard();
    const save = vi.fn();
    card.querySelector('[data-shortcut="save"]')!.addEventListener('click', save);
    expect(runOnCard('save', card, true)).toBeNull();
    expect(save).toHaveBeenCalledOnce();
    // guests get no save button at all
    expect(runOnCard('save', videoCard({ save: false }), false)).toBe(LOG_IN_TO_SAVE);
  });

  it('starts the summary and quiz, or goes to it once it has started', () => {
    const card = videoCard();
    const start = vi.fn();
    card.querySelector('.study-start')!.addEventListener('click', start);
    expect(runOnCard('quiz', card, false)).toBe('Writing a summary and quiz.');
    expect(start).toHaveBeenCalledOnce();

    const started = videoCard({ started: true });
    expect(runOnCard('quiz', started, false)).toBeNull();
    expect(document.activeElement).toBe(started.querySelector('#option'));
  });

  it('says the shortcut is for videos on any other card', () => {
    const reading = add('<article class="video-card reading-card"><a href="https://en.wikipedia.org/?curid=1">Read</a></article>').firstElementChild!;
    for (const shortcut of ['like', 'dislike', 'save', 'quiz'] as const) {
      expect(runOnCard(shortcut, reading, true)).toBe(VIDEOS_ONLY);
      expect(runOnCard(shortcut, undefined, true)).toBe(VIDEOS_ONLY);
    }
  });
});
