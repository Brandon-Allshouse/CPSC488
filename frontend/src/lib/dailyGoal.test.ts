import { describe, expect, it } from 'vitest';
import { goalFraction, nextFreezeAt, utcDayLabel } from './dailyGoal';

describe('utcDayLabel', () => {
  it('shows a UTC date as month and day', () => {
    expect(utcDayLabel('2026-12-05')).toBe('Dec 5');
    expect(utcDayLabel('2027-01-01')).toBe('Jan 1');
    expect(utcDayLabel('2026-12-31')).toBe('Dec 31');
  });

  it('gives nothing for something that is not a date', () => {
    expect(utcDayLabel('')).toBe('');
    expect(utcDayLabel('yesterday')).toBe('');
    expect(utcDayLabel('2026-13-45')).toBe('');
    expect(utcDayLabel('2026-12-05T00:00:00Z')).toBe('');
  });
});

describe('nextFreezeAt', () => {
  it('is the next multiple of seven above the streak', () => {
    expect(nextFreezeAt(0, 7)).toBe(7);
    expect(nextFreezeAt(6, 7)).toBe(7);
    expect(nextFreezeAt(7, 7)).toBe(14);
    expect(nextFreezeAt(13, 7)).toBe(14);
    expect(nextFreezeAt(-1, 7)).toBe(7);
  });
});

describe('goalFraction', () => {
  it('fills the ring up to the goal and no further', () => {
    expect(goalFraction(0, 5)).toBe(0);
    expect(goalFraction(4, 5)).toBe(0.8);
    expect(goalFraction(5, 5)).toBe(1);
    expect(goalFraction(12, 5)).toBe(1);
    expect(goalFraction(3, 0)).toBe(0);
  });
});
