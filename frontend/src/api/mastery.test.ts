// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { notifyLearningAction } from '../lib/learningActions';
import { ApiError, request } from './client';
import { allTopics, answerCheckpoint, fetchMastery, startCheckpoint, startPlacement, type MasteryOverview, type TopicMastery } from './mastery';

vi.mock('./client', async (load) => ({ ...await load<typeof import('./client')>(), request: vi.fn() }));
beforeEach(() => vi.resetAllMocks());

function topic(topicId: number, name: string): TopicMastery {
  return {
    topicId, topic: name, parent: null, level: 1, nextLevel: 2, rightAnswers: 1, rightNeeded: 3, videos: 1,
    videosNeeded: 2, status: 'locked', hint: 'Keep going.', retryAt: null, needsPractice: false, lastPracticed: null,
  };
}

describe('mastery API', () => {
  it('loads the overview from the signed-in user route', async () => {
    const overview = { maxLevel: 5, summary: { topics: 0, atLevelTwo: 0, ready: 0, needsPractice: 0 }, openCheckpoint: null, placements: [], subjects: [] };
    vi.mocked(request).mockResolvedValue(overview);
    await expect(fetchMastery()).resolves.toEqual(overview);
    expect(request).toHaveBeenCalledWith('/api/me/mastery');
  });

  it('starts a checkpoint with a POST and no body', async () => {
    vi.mocked(request).mockResolvedValue({ resumed: false, checkpoint: {} });
    await startCheckpoint(25);
    expect(request).toHaveBeenCalledWith('/api/me/mastery/topics/25/checkpoint', { method: 'POST' });
  });

  it('starts a placement with a POST to its own route and no body', async () => {
    vi.mocked(request).mockResolvedValue({ resumed: false, checkpoint: {} });
    await startPlacement(25);
    expect(request).toHaveBeenCalledWith('/api/me/mastery/topics/25/placement', { method: 'POST' });
  });

  it('sends only the question and choice for an answer', async () => {
    vi.mocked(request).mockResolvedValue({});
    await answerCheckpoint(9, 2, 3);
    expect(request).toHaveBeenCalledWith('/api/me/mastery/checkpoints/9/answers', {
      method: 'POST',
      body: '{"question":2,"choice":3}',
    });
  });

  it('passes errors like the rate limit through unchanged', async () => {
    vi.mocked(request).mockRejectedValue(new ApiError(429, 'Slow down a little.'));
    await expect(answerCheckpoint(9, 0, 1)).rejects.toEqual(new ApiError(429, 'Slow down a little.'));
  });

  it('lists every topic with each subject’s own entry first', () => {
    const overview: MasteryOverview = {
      maxLevel: 5, summary: { topics: 3, atLevelTwo: 0, ready: 0, needsPractice: 0 }, openCheckpoint: null, placements: [],
      subjects: [
        { subjectId: 1, subject: 'Math', own: topic(1, 'Math'), topics: [topic(25, 'Algebra 2')], topicsAtLevelTwo: 0 },
        { subjectId: 2, subject: 'Physics', own: null, topics: [topic(39, 'Mechanics')], topicsAtLevelTwo: 0 },
      ],
    };
    expect(allTopics(overview).map((t) => t.topic)).toEqual(['Math', 'Algebra 2', 'Mechanics']);
  });
});

// The daily goal ring reloads after each learning action (lib/learningActions).
vi.mock('../lib/learningActions', () => ({ notifyLearningAction: vi.fn() }));

describe('daily goal nudge', () => {
  it('tells the daily goal after a checkpoint answer the server accepted, not after one that failed', async () => {
    vi.mocked(request).mockResolvedValue({});
    await answerCheckpoint(3, 0, 1);
    expect(notifyLearningAction).toHaveBeenCalledTimes(1);
    vi.mocked(request).mockRejectedValue(new Error('offline'));
    await expect(answerCheckpoint(3, 0, 1)).rejects.toThrow('offline');
    expect(notifyLearningAction).toHaveBeenCalledTimes(1);
  });
});
