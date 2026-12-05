// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest';
import { prefersReducedMotion, scrollBehavior } from './motion';

// Pretends the system's "reduce motion" setting is on or off (jsdom has no matchMedia).
function fakeMotionSetting(reduce: boolean) {
  vi.stubGlobal('matchMedia', (query: string) => ({ matches: reduce && query === '(prefers-reduced-motion: reduce)' }));
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('scrollBehavior', () => {
  it('scrolls smoothly by default', () => {
    fakeMotionSetting(false);
    expect(scrollBehavior()).toBe('smooth');
  });

  it('jumps instead when the user asked for less motion', () => {
    fakeMotionSetting(true);
    expect(scrollBehavior()).toBe('auto');
  });

  it('still works in a browser without matchMedia', () => {
    vi.stubGlobal('matchMedia', undefined);
    expect(scrollBehavior()).toBe('smooth');
  });
});

describe('prefersReducedMotion', () => {
  it('is false by default', () => {
    fakeMotionSetting(false);
    expect(prefersReducedMotion()).toBe(false);
  });

  it('is true when the user asked for less motion', () => {
    fakeMotionSetting(true);
    expect(prefersReducedMotion()).toBe(true);
  });

  it('is false in a browser without matchMedia', () => {
    vi.stubGlobal('matchMedia', undefined);
    expect(prefersReducedMotion()).toBe(false);
  });
});
