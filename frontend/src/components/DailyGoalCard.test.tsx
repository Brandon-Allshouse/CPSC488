// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { fetchGoal, setDailyGoal, type GoalStatus } from '../api/goal';
import DailyGoalCard from './DailyGoalCard';

vi.mock('../api/goal', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/goal')>()),
  fetchGoal: vi.fn(),
  setDailyGoal: vi.fn(),
}));

const onLogout = vi.fn();

const status: GoalStatus = {
  today: '2026-12-07',
  dailyGoal: 5,
  choices: [
    { actions: 3, name: 'Casual' },
    { actions: 5, name: 'Regular' },
    { actions: 10, name: 'Serious' },
    { actions: 20, name: 'Intense' },
  ],
  doneToday: 2,
  met: false,
  streak: 3,
  freezesHeld: 0,
  maxFreezes: 2,
  freezeEveryDays: 7,
  freezesUsed: [],
};

beforeEach(() => vi.resetAllMocks());
afterEach(cleanup);

function radio(name: RegExp) {
  return screen.getByRole('radio', { name }) as HTMLInputElement;
}

describe('DailyGoalCard', () => {
  it('shows the four goals with the saved one picked', async () => {
    vi.mocked(fetchGoal).mockResolvedValue(status);
    render(<DailyGoalCard onLogout={onLogout} />);
    // can't be picked until the saved goal is known
    expect(radio(/Regular/).disabled).toBe(true);
    await waitFor(() => expect(radio(/Regular/).checked).toBe(true));
    expect(radio(/Regular/).disabled).toBe(false);
    for (const [name, count] of [[/Casual/, '3'], [/Serious/, '10'], [/Intense/, '20']] as const) {
      expect(radio(name).checked).toBe(false);
      expect(radio(name).value).toBe(count);
    }
    expect(screen.getByText(/Days end at midnight UTC/)).toBeTruthy();
    expect(screen.getByText(/What counts:/).parentElement?.textContent).toContain('flashcard you review');
    expect(screen.getByText(/Streak freezes:/).parentElement?.textContent).toContain('you can hold 2');
  });

  it('saves a click right away and shows what the server saved', async () => {
    vi.mocked(fetchGoal).mockResolvedValue(status);
    vi.mocked(setDailyGoal).mockResolvedValue({ ...status, dailyGoal: 20 });
    render(<DailyGoalCard onLogout={onLogout} />);
    await waitFor(() => expect(radio(/Regular/).checked).toBe(true));
    fireEvent.click(radio(/Intense/));
    expect((await screen.findByRole('status')).textContent).toBe('Saved. Your goal is 20 a day (2 done today).');
    expect(setDailyGoal).toHaveBeenCalledWith(20);
    expect(radio(/Intense/).checked).toBe(true);
    expect(radio(/Regular/).checked).toBe(false);
  });

  it('keeps the old goal and says so when saving fails', async () => {
    vi.mocked(fetchGoal).mockResolvedValue(status);
    vi.mocked(setDailyGoal).mockRejectedValue(new ApiError(0, 'offline'));
    render(<DailyGoalCard onLogout={onLogout} />);
    await waitFor(() => expect(radio(/Regular/).checked).toBe(true));
    fireEvent.click(radio(/Casual/));
    expect((await screen.findByRole('alert')).textContent).toBe("Couldn't save your daily goal. Try again.");
    expect(radio(/Regular/).checked).toBe(true);
  });

  it("shows the server's message, like a rate limit", async () => {
    vi.mocked(fetchGoal).mockResolvedValue(status);
    vi.mocked(setDailyGoal).mockRejectedValue(new ApiError(429, "You're making changes very fast. Wait a minute and try again."));
    render(<DailyGoalCard onLogout={onLogout} />);
    await waitFor(() => expect(radio(/Regular/).checked).toBe(true));
    fireEvent.click(radio(/Serious/));
    expect((await screen.findByRole('alert')).textContent).toContain('very fast');
  });

  it('sends a signed-out user to the login page', async () => {
    vi.mocked(fetchGoal).mockRejectedValue(new ApiError(401, 'Not logged in.'));
    render(<DailyGoalCard onLogout={onLogout} />);
    await waitFor(() => expect(onLogout).toHaveBeenCalled());
  });

  it('loads again from Try again after a failed load', async () => {
    vi.mocked(fetchGoal).mockRejectedValueOnce(new ApiError(0, 'offline')).mockResolvedValueOnce({ ...status, dailyGoal: 10 });
    render(<DailyGoalCard onLogout={onLogout} />);
    expect((await screen.findByRole('alert')).textContent).toContain("Couldn't load your daily goal.");
    fireEvent.click(screen.getByRole('button', { name: 'Try again' }));
    await waitFor(() => expect(radio(/Serious/).checked).toBe(true));
    expect(screen.queryByRole('alert')).toBeNull();
  });
});
