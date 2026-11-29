import { describe, expect, it } from 'vitest';
import { cn } from './utils';

describe('cn', () => {
  it('lets a later Tailwind class win over an earlier one', () => {
    expect(cn('px-4 py-2', 'px-2')).toBe('py-2 px-2');
  });

  it('skips false, null and undefined, so conditional classes work', () => {
    const pressed = false;
    expect(cn('chip', pressed && 'bg-primary', null, undefined, 'border')).toBe('chip border');
  });

  it('keeps classes that are not Tailwind conflicts', () => {
    expect(cn('video-card', 'flex', 'rounded-xl')).toBe('video-card flex rounded-xl');
  });
});
