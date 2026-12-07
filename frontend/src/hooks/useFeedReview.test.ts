// @vitest-environment jsdom
import { renderHook, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { fetchDueQuestions, type DueQuestion } from '../api/missedQuestions';
import { MAX_DUE_PER_REQUEST, useFeedReview } from './useFeedReview';

vi.mock('../api/missedQuestions', () => ({ fetchDueQuestions: vi.fn() }));

function question(n: number): DueQuestion {
  return {
    youtubeId: `missed${String(n).padStart(5, '0')}`,
    videoTitle: `Missed video ${n}`,
    creator: 'Test Channel',
    questionIndex: 0,
    question: `Question ${n}?`,
    options: ['a', 'b', 'c', 'd'],
    yourChoice: 1,
    missedAt: '2026-12-01T12:00:00Z',
    misses: 0,
  };
}

const names = (slots: (DueQuestion | null)[]) => slots.map((q) => q?.question ?? null);

afterEach(() => vi.resetAllMocks());

describe('useFeedReview', () => {
  it('asks for nothing for guests', () => {
    const { result } = renderHook(() => useFeedReview(null, 30));
    expect(fetchDueQuestions).not.toHaveBeenCalled();
    expect(result.current).toEqual([]);
  });

  it('waits until the feed reaches the 6th video', async () => {
    vi.mocked(fetchDueQuestions).mockResolvedValue([question(1)]);
    const { result, rerender } = renderHook(({ count }) => useFeedReview(1, count), { initialProps: { count: 5 } });
    expect(fetchDueQuestions).not.toHaveBeenCalled();
    rerender({ count: 6 });
    await waitFor(() => expect(names(result.current)).toEqual(['Question 1?']));
    expect(fetchDueQuestions).toHaveBeenCalledWith(1);
  });

  it('asks again as more pages load and never repeats a question', async () => {
    // the first question is still due on the second ask (scrolled past without answering)
    vi.mocked(fetchDueQuestions)
      .mockResolvedValueOnce([question(1)])
      .mockResolvedValueOnce([question(1), question(2)]);
    const { result, rerender } = renderHook(({ count }) => useFeedReview(1, count), { initialProps: { count: 10 } });
    await waitFor(() => expect(names(result.current)).toEqual(['Question 1?']));
    rerender({ count: 20 });
    await waitFor(() => expect(names(result.current)).toEqual(['Question 1?', 'Question 2?']));
    // one more than needed, to make room for the one already shown
    expect(fetchDueQuestions).toHaveBeenLastCalledWith(2);
  });

  it('leaves a spot empty when nothing new is due, and fills a later one', async () => {
    vi.mocked(fetchDueQuestions)
      .mockResolvedValueOnce([])
      .mockResolvedValueOnce([question(3)]);
    const { result, rerender } = renderHook(({ count }) => useFeedReview(1, count), { initialProps: { count: 10 } });
    await waitFor(() => expect(result.current).toEqual([null]));
    rerender({ count: 20 });
    await waitFor(() => expect(names(result.current)).toEqual([null, 'Question 3?']));
    // a decided spot is never asked about again
    rerender({ count: 25 });
    expect(fetchDueQuestions).toHaveBeenCalledTimes(2);
  });

  it('fills several spots at once when a long feed loads', async () => {
    vi.mocked(fetchDueQuestions).mockResolvedValue([question(1), question(2)]);
    const { result } = renderHook(() => useFeedReview(1, 30));
    await waitFor(() => expect(names(result.current)).toEqual(['Question 1?', 'Question 2?', null]));
    expect(fetchDueQuestions).toHaveBeenCalledWith(3);
  });

  it('never asks for more than the backend sends', async () => {
    vi.mocked(fetchDueQuestions).mockResolvedValue([]);
    renderHook(() => useFeedReview(1, 1000));
    await waitFor(() => expect(fetchDueQuestions).toHaveBeenCalledWith(MAX_DUE_PER_REQUEST));
  });

  it('leaves the feed without Review cards when the list fails', async () => {
    vi.mocked(fetchDueQuestions).mockRejectedValue(new ApiError(429, 'Slow down a little.'));
    const { result } = renderHook(() => useFeedReview(1, 6));
    await waitFor(() => expect(result.current).toEqual([null]));
  });

  it('starts again for another user', async () => {
    vi.mocked(fetchDueQuestions)
      .mockResolvedValueOnce([question(1)])
      .mockResolvedValueOnce([question(2)]);
    const { result, rerender } = renderHook(({ user }) => useFeedReview(user, 6), {
      initialProps: { user: 1 as number | null },
    });
    await waitFor(() => expect(names(result.current)).toEqual(['Question 1?']));
    rerender({ user: null });
    expect(result.current).toEqual([]);
    rerender({ user: 2 });
    await waitFor(() => expect(names(result.current)).toEqual(['Question 2?']));
  });
});
