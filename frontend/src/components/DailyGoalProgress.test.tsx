// @vitest-environment jsdom
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { fetchGoal, type GoalStatus } from '../api/goal';
import { notifyLearningAction } from '@/lib/learningActions';
import DailyGoalProgress from './DailyGoalProgress';

vi.mock('../api/goal', () => ({ fetchGoal: vi.fn() }));

const status: GoalStatus = {
  today: '2026-12-07',
  dailyGoal: 5,
  choices: [],
  doneToday: 4,
  met: false,
  streak: 6,
  freezesHeld: 0,
  maxFreezes: 2,
  freezeEveryDays: 7,
  freezesUsed: [],
};

beforeEach(() => vi.mocked(fetchGoal).mockResolvedValue(status));
afterEach(() => {
  cleanup();
  vi.resetAllMocks();
});

function ring() {
  return screen.getByRole('progressbar', { name: 'Daily goal' });
}

describe('DailyGoalProgress', () => {
  it("shows today's count against the goal", async () => {
    render(<DailyGoalProgress />);
    expect(await screen.findByText('4 of 5 today')).toBeTruthy();
    expect(ring().getAttribute('aria-valuenow')).toBe('4');
    expect(ring().getAttribute('aria-valuemax')).toBe('5');
    expect(ring().getAttribute('aria-valuetext')).toBe('4 of 5 today');
    expect(screen.getByRole('status').textContent).toBe('1 more to reach your goal');
    expect(screen.getByText('Days end at midnight UTC.')).toBeTruthy();
  });

  it('says so plainly when the goal is met, even past it', async () => {
    vi.mocked(fetchGoal).mockResolvedValue({ ...status, doneToday: 7, met: true });
    render(<DailyGoalProgress />);
    expect(await screen.findByText('7 of 5 today')).toBeTruthy();
    expect(screen.getByRole('status').textContent).toBe('Daily goal met. Nice work.');
    // the ring stops at full
    expect(ring().getAttribute('aria-valuenow')).toBe('5');
  });

  it('shows the streak and when the next freeze comes', async () => {
    render(<DailyGoalProgress />);
    expect(await screen.findByText('6-day streak')).toBeTruthy();
    expect(screen.getByText('No freezes yet, next at a 7-day streak')).toBeTruthy();
  });

  it('shows freezes held and the last one used, as a UTC day', async () => {
    vi.mocked(fetchGoal).mockResolvedValue({ ...status, streak: 9, freezesHeld: 1, freezesUsed: ['2026-12-05', '2026-11-20'] });
    render(<DailyGoalProgress />);
    expect(await screen.findByText('1 freeze saved, next at a 14-day streak')).toBeTruthy();
    expect(screen.getByText('Freeze used on Dec 5')).toBeTruthy();
    expect(screen.queryByText(/Nov 20/)).toBeNull();
  });

  it('says when no more freezes can be held', async () => {
    vi.mocked(fetchGoal).mockResolvedValue({ ...status, streak: 1, freezesHeld: 2 });
    render(<DailyGoalProgress />);
    expect(await screen.findByText('2 freezes saved (the most you can hold)')).toBeTruthy();
    expect(screen.getByText('1-day streak')).toBeTruthy();
  });

  it('asks the server again after each learning action', async () => {
    render(<DailyGoalProgress />);
    await screen.findByText('4 of 5 today');
    vi.mocked(fetchGoal).mockResolvedValue({ ...status, doneToday: 5, met: true });
    act(() => notifyLearningAction());
    expect(await screen.findByText('5 of 5 today')).toBeTruthy();
    expect(fetchGoal).toHaveBeenCalledTimes(2);
  });

  it('stops listening once it is gone', async () => {
    const { unmount } = render(<DailyGoalProgress />);
    await screen.findByText('4 of 5 today');
    unmount();
    notifyLearningAction();
    expect(fetchGoal).toHaveBeenCalledTimes(1);
  });

  it('links to the Account page to change the goal', async () => {
    const onChangeGoal = vi.fn();
    render(<DailyGoalProgress onChangeGoal={onChangeGoal} />);
    fireEvent.click(await screen.findByRole('button', { name: 'Change goal' }));
    expect(onChangeGoal).toHaveBeenCalledTimes(1);
  });

  it('says so quietly when it cannot load', async () => {
    vi.mocked(fetchGoal).mockRejectedValue(new ApiError(0, 'offline'));
    render(<DailyGoalProgress />);
    expect(await screen.findByText("Couldn't load your daily goal.")).toBeTruthy();
    await waitFor(() => expect(screen.queryByRole('progressbar')).toBeNull());
  });
});
