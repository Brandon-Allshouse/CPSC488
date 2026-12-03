// jsdom (the fake browser the component tests run in) doesn't have IntersectionObserver, which
// the feed uses to notice scrolling. This stand-in records what's being watched, and tests call
// scrollInto() to pretend an element scrolled into or out of view.
import { act } from '@testing-library/react';
import { vi } from 'vitest';

type Callback = (entries: Partial<IntersectionObserverEntry>[]) => void;

// Stands in for one IntersectionObserver; it only remembers its callback and targets.
class FakeObserver {
  targets: Element[] = [];

  constructor(public callback: Callback) {
    observers.push(this);
  }

  observe(target: Element) {
    this.targets.push(target);
  }

  unobserve() {}

  disconnect() {
    // indexOf is -1 if this one is already gone, and splice(-1, 1) would remove someone else's.
    const index = observers.indexOf(this);
    if (index >= 0) {
      observers.splice(index, 1);
    }
  }

  takeRecords() {
    return [];
  }
}

const observers: FakeObserver[] = [];

/** Swaps in the fake observer for this test. Call it in beforeEach, then use scrollInto(). */
export function useFakeIntersectionObserver() {
  observers.length = 0;
  vi.stubGlobal('IntersectionObserver', FakeObserver);
}

/** Pretends `target` scrolled so that `ratio` of it is visible (0 = gone, 1 = fully visible). */
export function scrollInto(target: Element, ratio = 1) {
  act(() => {
    for (const observer of [...observers]) {
      if (observer.targets.includes(target)) {
        observer.callback([{ target, isIntersecting: ratio > 0, intersectionRatio: ratio }]);
      }
    }
  });
}

/**
 * Keeps the observers watching `target` right now. Real observers can still fire after the page
 * has decided to stop watching (the callback is queued before the cleanup runs); calling the
 * returned function later replays that.
 */
export function keepObserversOf(target: Element) {
  const kept = observers.filter((observer) => observer.targets.includes(target));
  return () =>
    act(() => {
      for (const observer of kept) {
        observer.callback([{ target, isIntersecting: true, intersectionRatio: 1 }]);
      }
    });
}
