// @vitest-environment jsdom
import { renderHook, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { fetchQuickChecks, type QuickCheck } from '../api/quickChecks';
import { useFeedQuickChecks } from './useFeedQuickChecks';

vi.mock('../api/quickChecks', () => ({ fetchQuickChecks: vi.fn() }));

function checks(count: number, from = 1): QuickCheck[] {
  return Array.from({ length: count }, (_, i) => ({
    id: from + i,
    question: `Question ${from + i}?`,
    options: ['A', 'B', 'C', 'D'],
    topicId: 1,
    topicName: 'Biology',
    source: 'wikipedia' as const,
    sourceName: 'Wikipedia',
    license: 'CC BY-SA 4.0',
    licenseUrl: 'https://creativecommons.org/licenses/by-sa/4.0/',
    title: 'Biology',
    url: 'https://en.wikipedia.org/?curid=1',
  }));
}

afterEach(() => vi.resetAllMocks());

describe('useFeedQuickChecks', () => {
  it('loads questions for the topics and seed once', async () => {
    vi.mocked(fetchQuickChecks).mockResolvedValue({ signedIn: false, checks: checks(3) });
    const { result, rerender } = renderHook(() => useFeedQuickChecks([1, 2], 7, null));
    await waitFor(() => expect(result.current).toHaveLength(3));
    rerender();
    expect(fetchQuickChecks).toHaveBeenCalledTimes(1);
    expect(fetchQuickChecks).toHaveBeenCalledWith([1, 2], 7);
  });

  it('asks for nothing without topics', () => {
    const { result } = renderHook(() => useFeedQuickChecks([], 7, null));
    expect(fetchQuickChecks).not.toHaveBeenCalled();
    expect(result.current).toEqual([]);
  });

  it('asks again when someone signs in, and drops the old questions meanwhile', async () => {
    vi.mocked(fetchQuickChecks).mockResolvedValueOnce({ signedIn: false, checks: checks(2) });
    const { result, rerender } = renderHook(({ user }) => useFeedQuickChecks([1], 7, user), {
      initialProps: { user: null as number | null },
    });
    await waitFor(() => expect(result.current).toHaveLength(2));
    vi.mocked(fetchQuickChecks).mockResolvedValueOnce({ signedIn: true, checks: checks(1, 10) });
    rerender({ user: 5 });
    expect(result.current).toEqual([]);
    await waitFor(() => expect(result.current.map((check) => check.id)).toEqual([10]));
  });

  it('has none when they fail to load', async () => {
    vi.mocked(fetchQuickChecks).mockRejectedValue(new Error('down'));
    const { result } = renderHook(() => useFeedQuickChecks([1], 7, null));
    await waitFor(() => expect(fetchQuickChecks).toHaveBeenCalled());
    expect(result.current).toEqual([]);
  });
});
