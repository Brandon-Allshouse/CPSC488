// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { notifyLearningAction } from '../lib/learningActions';
import { ApiError, request } from './client';
import { fetchDueQuestions, fetchMissedQuestions, retryMissedQuestion } from './missedQuestions';

vi.mock('./client', async (load) => ({ ...await load<typeof import('./client')>(), request: vi.fn() }));
beforeEach(() => vi.resetAllMocks());

describe('missed questions API', () => {
  it('loads the list from the signed-in user route', async () => {
    vi.mocked(request).mockResolvedValue({ total: 0, due: 0, topics: [] });
    await expect(fetchMissedQuestions()).resolves.toEqual({ total: 0, due: 0, topics: [] });
    expect(request).toHaveBeenCalledWith('/api/me/missed-questions');
  });

  it('loads the due questions for the feed with a limit', async () => {
    vi.mocked(request).mockResolvedValue({ questions: [] });
    await expect(fetchDueQuestions(3)).resolves.toEqual([]);
    expect(request).toHaveBeenCalledWith('/api/me/review/due?limit=3');
  });

  it('sends only the question and choice for a retry', async () => {
    const result = { correct: true, answerIndex: 2, explanation: 'Because.', cleared: true };
    vi.mocked(request).mockResolvedValue(result);
    await expect(retryMissedQuestion('video000001', 1, 2)).resolves.toEqual(result);
    expect(request).toHaveBeenCalledWith('/api/me/missed-questions/video000001/answers', {
      method: 'POST',
      body: '{"question":1,"choice":2}',
    });
  });

  it('encodes the video id so it stays one path segment', async () => {
    await retryMissedQuestion('bad/id?x', 0, 0);
    expect(request).toHaveBeenCalledWith('/api/me/missed-questions/bad%2Fid%3Fx/answers', expect.anything());
  });

  it('passes errors like the rate limit through unchanged', async () => {
    vi.mocked(request).mockRejectedValue(new ApiError(429, 'Slow down a little.'));
    await expect(retryMissedQuestion('video000001', 0, 1)).rejects.toEqual(new ApiError(429, 'Slow down a little.'));
  });
});

// The daily goal ring reloads after each learning action (lib/learningActions).
vi.mock('../lib/learningActions', () => ({ notifyLearningAction: vi.fn() }));

describe('daily goal nudge', () => {
  it('tells the daily goal after a retry the server accepted, not after one that failed', async () => {
    vi.mocked(request).mockResolvedValue({});
    await retryMissedQuestion('abcdefghijk', 0, 1);
    expect(notifyLearningAction).toHaveBeenCalledTimes(1);
    vi.mocked(request).mockRejectedValue(new Error('offline'));
    await expect(retryMissedQuestion('abcdefghijk', 0, 1)).rejects.toThrow('offline');
    expect(notifyLearningAction).toHaveBeenCalledTimes(1);
  });
});
