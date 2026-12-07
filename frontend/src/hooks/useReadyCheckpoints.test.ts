// @vitest-environment jsdom
import { renderHook, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import { fetchMastery, type MasteryOverview, type MasteryStatus, type TopicMastery } from '../api/mastery';
import { useReadyCheckpoints } from './useReadyCheckpoints';

vi.mock('../api/mastery', async (load) => ({ ...await load<typeof import('../api/mastery')>(), fetchMastery: vi.fn() }));

function topic(topicId: number, name: string, status: MasteryStatus): TopicMastery {
  return {
    topicId, topic: name, parent: null, level: 1, nextLevel: 2, rightAnswers: 3, rightNeeded: 3, videos: 2,
    videosNeeded: 2, status, hint: '', retryAt: null, needsPractice: false, lastPracticed: null,
  };
}

const overview: MasteryOverview = {
  maxLevel: 5, summary: { topics: 3, atLevelTwo: 0, ready: 1, needsPractice: 0 }, openCheckpoint: null, placements: [],
  subjects: [{
    subjectId: 1, subject: 'Math', own: null, topicsAtLevelTwo: 0,
    topics: [topic(25, 'Algebra 2', 'ready'), topic(28, 'Calculus', 'locked'), topic(30, 'Statistics', 'open')],
  }],
};

beforeEach(() => vi.resetAllMocks());

it('keeps only topics with a checkpoint ready or open', async () => {
  vi.mocked(fetchMastery).mockResolvedValue(overview);
  const { result } = renderHook(() => useReadyCheckpoints(7));
  await waitFor(() => expect(result.current.map((t) => t.topic)).toEqual(['Algebra 2', 'Statistics']));
});

it('asks nothing for guests', () => {
  const { result } = renderHook(() => useReadyCheckpoints(null));
  expect(result.current).toEqual([]);
  expect(fetchMastery).not.toHaveBeenCalled();
});

it('gives none when the request fails', async () => {
  vi.mocked(fetchMastery).mockRejectedValue(new Error('down'));
  const { result } = renderHook(() => useReadyCheckpoints(7));
  await waitFor(() => expect(fetchMastery).toHaveBeenCalled());
  expect(result.current).toEqual([]);
});

it('drops the last account’s topics when someone else signs in', async () => {
  vi.mocked(fetchMastery).mockResolvedValueOnce(overview).mockReturnValueOnce(new Promise(() => {}));
  const { result, rerender } = renderHook(({ id }) => useReadyCheckpoints(id), { initialProps: { id: 7 as number | null } });
  await waitFor(() => expect(result.current).toHaveLength(2));
  rerender({ id: 8 });
  expect(result.current).toEqual([]);
});
