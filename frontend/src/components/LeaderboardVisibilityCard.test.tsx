// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { fetchLeaderboardVisibility, setLeaderboardVisibility } from '../api/leaderboard';
import LeaderboardVisibilityCard from './LeaderboardVisibilityCard';

vi.mock('../api/leaderboard', () => ({ fetchLeaderboardVisibility: vi.fn(), setLeaderboardVisibility: vi.fn() }));

const onLogout = vi.fn();

beforeEach(() => vi.resetAllMocks());
afterEach(cleanup);

function checkbox() {
  return screen.getByRole('checkbox', { name: 'Show me on the leaderboard' }) as HTMLInputElement;
}

describe('LeaderboardVisibilityCard', () => {
  it('loads the saved setting', async () => {
    vi.mocked(fetchLeaderboardVisibility).mockResolvedValue(false);
    render(<LeaderboardVisibilityCard onLogout={onLogout} />);
    // off until it's known, so it can't be clicked before then
    expect(checkbox().disabled).toBe(true);
    await waitFor(() => expect(checkbox().disabled).toBe(false));
    expect(checkbox().checked).toBe(false);
  });

  it('saves a click right away and says what it means', async () => {
    vi.mocked(fetchLeaderboardVisibility).mockResolvedValue(true);
    vi.mocked(setLeaderboardVisibility).mockResolvedValue(false);
    render(<LeaderboardVisibilityCard onLogout={onLogout} />);
    await waitFor(() => expect(checkbox().disabled).toBe(false));
    fireEvent.click(checkbox());
    expect((await screen.findByRole('status')).textContent).toBe('Saved. Only you can see your place on the leaderboard.');
    expect(setLeaderboardVisibility).toHaveBeenCalledWith(false);
    expect(checkbox().checked).toBe(false);

    vi.mocked(setLeaderboardVisibility).mockResolvedValue(true);
    fireEvent.click(checkbox());
    await waitFor(() => expect(screen.getByRole('status').textContent).toBe('Saved. Others can see you on the leaderboard.'));
  });

  it('shows an error and keeps the old value when saving fails', async () => {
    vi.mocked(fetchLeaderboardVisibility).mockResolvedValue(true);
    vi.mocked(setLeaderboardVisibility).mockRejectedValue(new ApiError(0, 'offline'));
    render(<LeaderboardVisibilityCard onLogout={onLogout} />);
    await waitFor(() => expect(checkbox().disabled).toBe(false));
    fireEvent.click(checkbox());
    expect((await screen.findByRole('alert')).textContent).toBe("Couldn't save this setting. Try again.");
    expect(checkbox().checked).toBe(true);
  });

  it('sends a signed-out user to the login page', async () => {
    vi.mocked(fetchLeaderboardVisibility).mockRejectedValue(new ApiError(401, 'Not logged in.'));
    render(<LeaderboardVisibilityCard onLogout={onLogout} />);
    await waitFor(() => expect(onLogout).toHaveBeenCalled());
  });

  it('says so when the setting cannot be loaded', async () => {
    vi.mocked(fetchLeaderboardVisibility).mockRejectedValue(new ApiError(500, 'Something went wrong.'));
    render(<LeaderboardVisibilityCard onLogout={onLogout} />);
    expect((await screen.findByRole('alert')).textContent).toContain('Something went wrong.');
  });

  it('loads again from Try again after a failed load', async () => {
    vi.mocked(fetchLeaderboardVisibility).mockRejectedValueOnce(new ApiError(0, 'offline')).mockResolvedValueOnce(false);
    render(<LeaderboardVisibilityCard onLogout={onLogout} />);
    expect((await screen.findByRole('alert')).textContent).toContain("Couldn't load this setting.");
    expect(checkbox().disabled).toBe(true);
    fireEvent.click(screen.getByRole('button', { name: 'Try again' }));
    await waitFor(() => expect(checkbox().disabled).toBe(false));
    expect(checkbox().checked).toBe(false);
    expect(screen.queryByRole('alert')).toBeNull();
    expect(fetchLeaderboardVisibility).toHaveBeenCalledTimes(2);
  });
});
