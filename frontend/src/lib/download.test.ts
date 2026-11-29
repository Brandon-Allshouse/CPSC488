// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest';
import { saveFile } from './download';

afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
});

// jsdom has no object URLs, so fake both halves.
function stubObjectUrls() {
  const revokeObjectURL = vi.fn();
  URL.createObjectURL = vi.fn(() => 'blob:test');
  URL.revokeObjectURL = revokeObjectURL;
  return { revokeObjectURL };
}

describe('saveFile', () => {
  it('clicks a link with the file name and then frees the url', () => {
    vi.useFakeTimers();
    const { revokeObjectURL } = stubObjectUrls();
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) {
      expect(this.download).toBe('notes.txt');
      expect(this.getAttribute('href')).toBe('blob:test');
    });

    saveFile(new Blob(['hi']), 'notes.txt');

    expect(click).toHaveBeenCalledTimes(1);
    expect(document.querySelector('a')).toBeNull();
    vi.runAllTimers();
    expect(revokeObjectURL).toHaveBeenCalledWith('blob:test');
  });

  it('still removes the link and frees the url when the click throws', () => {
    vi.useFakeTimers();
    const { revokeObjectURL } = stubObjectUrls();
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {
      throw new Error('blocked');
    });

    expect(() => saveFile(new Blob(['hi']), 'notes.txt')).toThrow('blocked');
    expect(document.querySelector('a')).toBeNull();
    vi.runAllTimers();
    expect(revokeObjectURL).toHaveBeenCalledWith('blob:test');
  });
});
