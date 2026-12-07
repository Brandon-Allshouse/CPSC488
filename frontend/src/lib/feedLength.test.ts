// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest';
import { loadFeedLength, saveFeedLength } from './feedLength';

afterEach(() => {
  localStorage.clear();
  vi.restoreAllMocks();
});

describe('feed length', () => {
  it('is any when nothing was picked before', () => {
    expect(loadFeedLength()).toBe('any');
  });

  it('remembers the last choice', () => {
    saveFeedLength('short');
    expect(loadFeedLength()).toBe('short');
    saveFeedLength('long');
    expect(loadFeedLength()).toBe('long');
  });

  it('treats anything else in storage as any, since storage can be edited by hand', () => {
    for (const stored of ['Shorts', 'medium', '<script>', '']) {
      localStorage.setItem('brainfeed-feed-length', stored);
      expect(loadFeedLength()).toBe('any');
    }
  });

  it('still works when storage is blocked', () => {
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new Error('blocked');
    });
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new Error('blocked');
    });
    expect(() => saveFeedLength('short')).not.toThrow();
    expect(loadFeedLength()).toBe('any');
  });
});
