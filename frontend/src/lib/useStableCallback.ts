import { useCallback, useLayoutEffect, useRef } from 'react';

/**
 * A function that keeps the same identity across renders but always runs the latest `fn`. The feed
 * passes these to every VideoCard, so a memoized card doesn't re-render just because FeedPage did
 * (e.g. on every scroll). Only call the result from event handlers or effects, not during render.
 */
export function useStableCallback<Args extends unknown[], Result>(fn: (...args: Args) => Result) {
  const latest = useRef(fn);
  useLayoutEffect(() => {
    latest.current = fn;
  });
  return useCallback((...args: Args) => latest.current(...args), []);
}
