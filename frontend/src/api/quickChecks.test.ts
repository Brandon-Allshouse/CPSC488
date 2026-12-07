// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { notifyLearningAction } from '../lib/learningActions';
import { request } from './client';
import { answerQuickCheck, fetchAdminQuickCheckSets, fetchQuickChecks, rewriteQuickCheckSet } from './quickChecks';

vi.mock('./client', async (load) => ({ ...await load<typeof import('./client')>(), request: vi.fn() }));
vi.mock('../lib/learningActions', () => ({ notifyLearningAction: vi.fn() }));
beforeEach(() => vi.resetAllMocks());

function check(id: number) {
  return {
    id,
    question: 'Which gas do plants release?',
    options: ['Nitrogen', 'Oxygen', 'Helium', 'Argon'],
    topicId: 3,
    topicName: 'Biology',
    source: 'wikipedia' as const,
    sourceName: 'Wikipedia',
    license: 'CC BY-SA 4.0',
    licenseUrl: 'https://creativecommons.org/licenses/by-sa/4.0/',
    title: 'Photosynthesis',
    url: 'https://en.wikipedia.org/?curid=5',
  };
}

describe('Quick checks API', () => {
  it('asks for questions by topics, seed and limit', async () => {
    vi.mocked(request).mockResolvedValue({ signedIn: true, checks: [check(1)] });
    await expect(fetchQuickChecks([3, 4], 42, 5)).resolves.toEqual({ signedIn: true, checks: [check(1)] });
    expect(request).toHaveBeenCalledWith('/api/quick-checks?topics=3%2C4&seed=42&limit=5');
    await fetchQuickChecks([3], 1);
    expect(request).toHaveBeenLastCalledWith('/api/quick-checks?topics=3&seed=1&limit=20');
  });

  it('drops questions with a link or license the backend never builds, or without four options', async () => {
    vi.mocked(request).mockResolvedValue({
      signedIn: 'yes',
      checks: [
        check(1),
        { ...check(2), url: 'javascript:alert(1)' },
        { ...check(3), url: 'https://evil.example/?curid=1' },
        { ...check(4), source: 'blog' },
        { ...check(5), licenseUrl: 'https://evil.example/license' },
        { ...check(6), options: ['Only', 'three', 'options'] },
        { ...check(7), source: 'arxiv', url: 'https://arxiv.org/abs/2301.01234' },
      ],
    });
    const result = await fetchQuickChecks([3], 1);
    expect(result.checks.map((item) => item.id)).toEqual([1, 7]);
    // only a real true counts as signed in
    expect(result.signedIn).toBe(false);
  });

  it('sends only the choice, and nudges the goal ring only when the answer counted', async () => {
    vi.mocked(request).mockResolvedValue({ correct: true, answerIndex: 1, explanation: 'E.', signedIn: true, countsTowardGoal: true });
    await answerQuickCheck(9, 1);
    expect(request).toHaveBeenCalledWith('/api/quick-checks/9/answer', { method: 'POST', body: '{"choice":1}' });
    expect(notifyLearningAction).toHaveBeenCalledTimes(1);
    vi.mocked(request).mockResolvedValue({ correct: true, answerIndex: 1, explanation: 'E.', signedIn: false, countsTowardGoal: false });
    await answerQuickCheck(9, 1);
    expect(notifyLearningAction).toHaveBeenCalledTimes(1);
  });

  it('lists and rewrites sets for admins', async () => {
    vi.mocked(request).mockResolvedValue({ sets: [] });
    await fetchAdminQuickCheckSets('  photo ');
    expect(request).toHaveBeenCalledWith('/api/admin/quick-checks?q=photo');
    await fetchAdminQuickCheckSets(' ');
    expect(request).toHaveBeenLastCalledWith('/api/admin/quick-checks');
    vi.mocked(request).mockResolvedValue(undefined);
    await rewriteQuickCheckSet(4, 'Wrong answer key');
    expect(request).toHaveBeenLastCalledWith('/api/admin/quick-checks/4/rewrite', {
      method: 'POST',
      body: '{"reason":"Wrong answer key"}',
    });
  });
});
