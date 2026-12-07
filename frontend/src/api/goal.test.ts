import { beforeEach, describe, expect, it, vi } from 'vitest';
import { request } from './client';
import { DAILY_GOALS, fetchGoal, setDailyGoal, type GoalStatus } from './goal';

vi.mock('./client', () => ({ request: vi.fn() }));
beforeEach(() => vi.resetAllMocks());

const status: GoalStatus = {
  today: '2026-12-07',
  dailyGoal: 5,
  choices: [],
  doneToday: 4,
  met: false,
  streak: 6,
  freezesHeld: 1,
  maxFreezes: 2,
  freezeEveryDays: 7,
  freezesUsed: ['2026-12-05'],
};

describe('goal api', () => {
  it('offers the same four goals as the backend', () => {
    expect(DAILY_GOALS).toEqual([3, 5, 10, 20]);
  });

  it('reads the goal', async () => {
    vi.mocked(request).mockResolvedValue(status);
    expect(await fetchGoal()).toEqual(status);
    expect(request).toHaveBeenCalledWith('/api/me/goal');
  });

  it('saves a goal as a JSON number', async () => {
    vi.mocked(request).mockResolvedValue({ ...status, dailyGoal: 10 });
    expect((await setDailyGoal(10)).dailyGoal).toBe(10);
    expect(request).toHaveBeenCalledWith('/api/me/goal', { method: 'PUT', body: '{"dailyGoal":10}' });
  });

  it('passes errors on to the page', async () => {
    vi.mocked(request).mockRejectedValue(new Error('offline'));
    await expect(fetchGoal()).rejects.toThrow('offline');
  });
});
