// @vitest-environment jsdom
import { renderHook } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { useStableCallback } from './useStableCallback';

describe('useStableCallback', () => {
  it('gives back the same function after a rerender', () => {
    const { result, rerender } = renderHook(({ n }) => useStableCallback(() => n), { initialProps: { n: 1 } });
    const first = result.current;
    rerender({ n: 2 });
    expect(result.current).toBe(first);
  });

  it('runs the newest version, not the one from the first render', () => {
    const { result, rerender } = renderHook(({ n }) => useStableCallback((add: number) => n + add), { initialProps: { n: 1 } });
    rerender({ n: 10 });
    expect(result.current(5)).toBe(15);
  });
});
