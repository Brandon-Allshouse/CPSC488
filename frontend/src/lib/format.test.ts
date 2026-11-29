import { describe, expect, it } from 'vitest';
import { timeAgo, videoLength } from './format';

const now = Date.parse('2026-10-22T12:00:00Z');

describe('timeAgo', () => {
  it('uses the biggest unit that fits', () => {
    expect(timeAgo('2026-07-22T12:00:00Z', now)).toBe('3 months ago');
    expect(timeAgo('2024-10-01T12:00:00Z', now)).toBe('2 years ago');
    expect(timeAgo('2026-10-22T09:00:00Z', now)).toBe('3 hours ago');
  });

  it('says yesterday and just now in words', () => {
    expect(timeAgo('2026-10-21T12:00:00Z', now)).toBe('yesterday');
    expect(timeAgo('2026-10-22T11:59:50Z', now)).toBe('just now');
  });

  it('returns null for a missing or broken date', () => {
    expect(timeAgo(undefined, now)).toBeNull();
    expect(timeAgo('not a date', now)).toBeNull();
  });
});

describe('videoLength', () => {
  it('shows minutes and seconds like YouTube', () => {
    expect(videoLength(45)).toBe('0:45');
    expect(videoLength(185)).toBe('3:05');
    expect(videoLength(724)).toBe('12:04');
  });

  it('adds hours for long videos', () => {
    expect(videoLength(3720)).toBe('1:02:00');
    expect(videoLength(3600 * 2 + 9)).toBe('2:00:09');
  });

  it('leaves out lengths we do not know or that make no sense', () => {
    expect(videoLength(null)).toBeNull();
    expect(videoLength(undefined)).toBeNull();
    expect(videoLength(0)).toBeNull();
    expect(videoLength(-5)).toBeNull();
    expect(videoLength(Number.NaN)).toBeNull();
  });
});
