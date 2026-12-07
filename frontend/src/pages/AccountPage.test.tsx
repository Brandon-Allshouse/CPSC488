// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { deleteAccount } from '../api/auth';
import { fetchGoal, type GoalStatus } from '../api/goal';
import { fetchLeaderboardVisibility } from '../api/leaderboard';
import { fetchMfaStatus } from '../api/mfa';
import { ApiError } from '../api/client';
import AccountPage from './AccountPage';

vi.mock('../api/auth', () => ({ deleteAccount: vi.fn() }));
// The leaderboard card loads its setting on its own; it's tested in LeaderboardVisibilityCard.test.tsx.
vi.mock('../api/leaderboard', () => ({ fetchLeaderboardVisibility: vi.fn(), setLeaderboardVisibility: vi.fn() }));
beforeEach(() => vi.mocked(fetchLeaderboardVisibility).mockResolvedValue(true));
// The daily goal card loads on its own too; DailyGoalCard.test.tsx covers it.
vi.mock('../api/goal', async (importOriginal) => ({ ...(await importOriginal<typeof import('../api/goal')>()), fetchGoal: vi.fn(), setDailyGoal: vi.fn() }));
beforeEach(() => vi.mocked(fetchGoal).mockResolvedValue(goalStatus));
// The two-step card loads its status; TwoStepCard.test.tsx covers it. Off unless a test says otherwise.
vi.mock('../api/mfa', () => ({ fetchMfaStatus: vi.fn() }));
beforeEach(() => vi.mocked(fetchMfaStatus).mockResolvedValue({ enabled: false, recoveryCodesLeft: 0 }));

// Two-step on: waits for the card to load so the page knows to ask for a code.
async function renderWithTwoStep() {
  vi.mocked(fetchMfaStatus).mockResolvedValue({ enabled: true, recoveryCodesLeft: 10 });
  render(<AccountPage user={testUser} {...handlers} />);
  await screen.findByText(/^On\./);
  // the card tells the page in an effect just after it draws, so wait for the fields it adds
  await screen.findAllByLabelText('Two-step code');
}

const goalStatus: GoalStatus = {
  today: '2026-12-07',
  dailyGoal: 10,
  choices: [{ actions: 3, name: 'Casual' }, { actions: 5, name: 'Regular' }, { actions: 10, name: 'Serious' }, { actions: 20, name: 'Intense' }],
  doneToday: 2,
  met: false,
  streak: 4,
  freezesHeld: 0,
  maxFreezes: 2,
  freezeEveryDays: 7,
  freezesUsed: [],
};
const testUser = { id: 1, email: 'test@sru.edu', username: 'testuser', createdAt: '2026-10-05T00:00:00Z', admin: false };
const handlers = {
  onBack: vi.fn(),
  onEditInterests: vi.fn(),
  onShowLikedVideos: vi.fn(),
  onShowLeaderboard: vi.fn(),
  onLogout: vi.fn(),
  onAccountDeleted: vi.fn(),
};

afterEach(() => {
  cleanup();
  vi.resetAllMocks();
});

function deleteButton() {
  return screen.getByRole('button', { name: 'Delete my account' }) as HTMLButtonElement;
}

function fillIn(password = 'quiet lemon river walk', confirm = true) {
  fireEvent.change(screen.getByLabelText('Your password'), { target: { value: password } });
  if (confirm) fireEvent.click(screen.getByRole('checkbox', { name: /deleted for good/ }));
}

describe('AccountPage', () => {
  it('has the leaderboard setting', async () => {
    render(<AccountPage user={testUser} {...handlers} />);
    const show = screen.getByRole('checkbox', { name: 'Show me on the leaderboard' }) as HTMLInputElement;
    await waitFor(() => expect(show.disabled).toBe(false));
    expect(show.checked).toBe(true);
  });

  it('has the daily goal setting', async () => {
    render(<AccountPage user={testUser} {...handlers} />);
    const serious = screen.getByRole('radio', { name: /Serious/ }) as HTMLInputElement;
    await waitFor(() => expect(serious.checked).toBe(true));
    expect(screen.getByText(/What counts:/)).toBeTruthy();
  });

  it('shows who is signed in, as plain text', () => {
    render(<AccountPage user={{ ...testUser, username: '<b>testuser</b>' }} {...handlers} />);
    expect(screen.getByRole('heading', { name: 'Account' })).toBeTruthy();
    // the Profile menu shows the username too, so look inside the page itself
    const page = within(document.getElementById('account-page')!);
    expect(page.getByText('<b>testuser</b>')).toBeTruthy();
    expect(page.getByText('test@sru.edu')).toBeTruthy();
    expect(page.getByText('October 2026')).toBeTruthy();
    expect(document.querySelector('b')).toBeNull();
  });

  it('has the two-step verification card', async () => {
    render(<AccountPage user={testUser} {...handlers} />);
    expect(screen.getByText('Two-step verification')).toBeTruthy();
    expect(await screen.findByRole('button', { name: 'Set up' })).toBeTruthy();
  });

  it('needs the password and the checkbox before it can delete', () => {
    render(<AccountPage user={testUser} {...handlers} />);
    expect(deleteButton().disabled).toBe(true);
    fillIn('quiet lemon river walk', false);
    expect(deleteButton().disabled).toBe(true);
    fireEvent.click(screen.getByRole('checkbox', { name: /deleted for good/ }));
    expect(deleteButton().disabled).toBe(false);
    expect(screen.getByLabelText('Your password').getAttribute('type')).toBe('password');
  });

  it('deletes with the password and then signs out to the login page', async () => {
    vi.mocked(deleteAccount).mockResolvedValue(undefined);
    render(<AccountPage user={testUser} {...handlers} />);
    fillIn();
    const button = deleteButton();
    fireEvent.click(button);
    // a double click only sends one request
    fireEvent.click(button);

    await vi.waitFor(() => expect(handlers.onAccountDeleted).toHaveBeenCalledTimes(1));
    expect(deleteAccount).toHaveBeenCalledTimes(1);
    expect(deleteAccount).toHaveBeenCalledWith('quiet lemon river walk');
    expect(handlers.onLogout).not.toHaveBeenCalled();
  });

  it('shows the backend message for a wrong password and keeps the account', async () => {
    vi.mocked(deleteAccount).mockRejectedValue(new ApiError(403, "That password isn't right."));
    render(<AccountPage user={testUser} {...handlers} />);
    fillIn('not the right password');
    fireEvent.click(deleteButton());

    expect((await screen.findByRole('alert')).textContent).toContain("That password isn't right.");
    expect(handlers.onAccountDeleted).not.toHaveBeenCalled();
    expect(deleteButton().disabled).toBe(false);
  });

  it('goes back to sign in when the session has already ended', async () => {
    vi.mocked(deleteAccount).mockRejectedValue(new ApiError(401, 'Not logged in.'));
    render(<AccountPage user={testUser} {...handlers} />);
    fillIn();
    fireEvent.click(deleteButton());

    await vi.waitFor(() => expect(handlers.onLogout).toHaveBeenCalledTimes(1));
    expect(handlers.onAccountDeleted).not.toHaveBeenCalled();
  });

  it('asks for no two-step code when two-step is off', async () => {
    vi.mocked(deleteAccount).mockResolvedValue(undefined);
    render(<AccountPage user={testUser} {...handlers} />);
    await screen.findByRole('button', { name: 'Set up' });
    expect(screen.queryByLabelText('Two-step code')).toBeNull();
    fillIn();
    fireEvent.click(deleteButton());
    await vi.waitFor(() => expect(handlers.onAccountDeleted).toHaveBeenCalledTimes(1));
    expect(deleteAccount).toHaveBeenCalledWith('quiet lemon river walk');
  });

  it('needs a two-step code to delete when two-step is on, and sends it', async () => {
    vi.mocked(deleteAccount).mockResolvedValue(undefined);
    await renderWithTwoStep();
    // both the password card and the delete form ask for one
    expect(screen.getAllByLabelText('Two-step code')).toHaveLength(2);
    const codeInput = document.getElementById('delete-code') as HTMLInputElement;
    expect(codeInput.getAttribute('autocomplete')).toBe('one-time-code');
    // no number pad: recovery codes have letters
    expect(codeInput.getAttribute('inputmode')).toBeNull();
    expect(codeInput.getAttribute('aria-describedby')).toBe('delete-code-help');

    fillIn();
    expect(deleteButton().disabled).toBe(true);
    fireEvent.change(codeInput, { target: { value: '123456' } });
    expect(deleteButton().disabled).toBe(false);
    fireEvent.click(deleteButton());

    await vi.waitFor(() => expect(handlers.onAccountDeleted).toHaveBeenCalledTimes(1));
    expect(deleteAccount).toHaveBeenCalledWith('quiet lemon river walk', '123456');
  });

  it('refuses letters in an app code next to the form and keeps the account', async () => {
    await renderWithTwoStep();
    fillIn();
    fireEvent.change(document.getElementById('delete-code') as HTMLInputElement, { target: { value: '12o456' } });
    fireEvent.click(deleteButton());

    const form = deleteButton().closest('form') as HTMLFormElement;
    expect(within(form).getByRole('alert').textContent).toContain('6-digit code from your app');
    expect(deleteAccount).not.toHaveBeenCalled();
  });

  it('shows the message for a wrong two-step code and clears just the code', async () => {
    vi.mocked(deleteAccount).mockRejectedValue(new ApiError(403, "That code isn't right."));
    await renderWithTwoStep();
    fillIn();
    const codeInput = document.getElementById('delete-code') as HTMLInputElement;
    fireEvent.change(codeInput, { target: { value: '000000' } });
    fireEvent.click(deleteButton());

    expect((await screen.findByRole('alert')).textContent).toContain("That code isn't right.");
    expect(codeInput.value).toBe('');
    expect((screen.getByLabelText('Your password') as HTMLInputElement).value).toBe('quiet lemon river walk');
    expect(deleteButton().disabled).toBe(true);
    expect(handlers.onAccountDeleted).not.toHaveBeenCalled();
  });

  it('has nothing to delete for guests', () => {
    render(<AccountPage user={null} {...handlers} />);
    expect(screen.queryByRole('button', { name: 'Delete my account' })).toBeNull();
    expect(screen.getByText(/Guests don.t have an account/)).toBeTruthy();
  });
});
