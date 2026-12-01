// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { changeUsername } from '../api/auth';
import { ApiError } from '../api/client';
import ChangeUsernameCard from './ChangeUsernameCard';

vi.mock('../api/auth', () => ({ changeUsername: vi.fn() }));

const testUser = { id: 1, email: 'test@sru.edu', username: 'testuser', createdAt: '2026-10-05T00:00:00Z', admin: false };

afterEach(() => {
  cleanup();
  vi.resetAllMocks();
});

function saveButton() {
  return screen.getByRole('button', { name: /save username/i }) as HTMLButtonElement;
}

function fillIn(username: string, password = 'quiet lemon river walk') {
  fireEvent.change(screen.getByLabelText('New username'), { target: { value: username } });
  fireEvent.change(screen.getByLabelText('Password'), { target: { value: password } });
  fireEvent.click(saveButton());
}

describe('ChangeUsernameCard', () => {
  it('starts with the current username and nothing to save', () => {
    render(<ChangeUsernameCard user={testUser} onUserUpdated={vi.fn()} onLogout={vi.fn()} />);
    expect((screen.getByLabelText('New username') as HTMLInputElement).value).toBe('testuser');
    expect(saveButton().disabled).toBe(true);
  });

  it('saves the new username and tells the app', async () => {
    const updated = { ...testUser, username: 'new_name' };
    vi.mocked(changeUsername).mockResolvedValue(updated);
    const onUserUpdated = vi.fn();
    render(<ChangeUsernameCard user={testUser} onUserUpdated={onUserUpdated} onLogout={vi.fn()} />);
    fillIn('  new_name ');

    expect((await screen.findByRole('status')).textContent).toContain('Username changed');
    expect(changeUsername).toHaveBeenCalledWith('new_name', 'quiet lemon river walk');
    expect(onUserUpdated).toHaveBeenCalledWith(updated);
    expect((screen.getByLabelText('Password') as HTMLInputElement).value).toBe('');
  });

  it('checks the username and password before sending anything', () => {
    render(<ChangeUsernameCard user={testUser} onUserUpdated={vi.fn()} onLogout={vi.fn()} />);
    fillIn('ab');
    expect(screen.getByRole('alert').textContent).toContain('3-30 characters');
    fillIn('<b>hi</b>');
    expect(screen.getByRole('alert').textContent).toContain('3-30 characters');
    fillIn('new_name', '');
    expect(screen.getByRole('alert').textContent).toContain('Enter your password');
    expect(changeUsername).not.toHaveBeenCalled();
  });

  it('shows the backend message when the name is taken', async () => {
    vi.mocked(changeUsername).mockRejectedValue(new ApiError(409, 'That username is already taken.'));
    const onUserUpdated = vi.fn();
    render(<ChangeUsernameCard user={testUser} onUserUpdated={onUserUpdated} onLogout={vi.fn()} />);
    fillIn('otheruser');

    expect((await screen.findByRole('alert')).textContent).toContain('already taken');
    expect(onUserUpdated).not.toHaveBeenCalled();
  });

  it('goes to the login page if the session already ended', async () => {
    vi.mocked(changeUsername).mockRejectedValue(new ApiError(401, 'Not logged in.'));
    const onLogout = vi.fn();
    render(<ChangeUsernameCard user={testUser} onUserUpdated={vi.fn()} onLogout={onLogout} />);
    fillIn('new_name');
    await vi.waitFor(() => expect(onLogout).toHaveBeenCalledTimes(1));
  });
});
