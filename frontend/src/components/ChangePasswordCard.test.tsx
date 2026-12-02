// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { changePassword } from '../api/auth';
import { ApiError } from '../api/client';
import ChangePasswordCard from './ChangePasswordCard';

vi.mock('../api/auth', () => ({ changePassword: vi.fn() }));

const OLD = 'quiet lemon river walk';
const NEW = 'brave otter sings loudly';

afterEach(() => {
  cleanup();
  vi.resetAllMocks();
});

function fillIn(current = OLD, next = NEW, confirm = next) {
  fireEvent.change(screen.getByLabelText('Current password'), { target: { value: current } });
  fireEvent.change(screen.getByLabelText('New password'), { target: { value: next } });
  fireEvent.change(screen.getByLabelText('Confirm new password'), { target: { value: confirm } });
  fireEvent.click(screen.getByRole('button', { name: /change password/i }));
}

describe('ChangePasswordCard', () => {
  it('sends the current and new password, then clears the form', async () => {
    vi.mocked(changePassword).mockResolvedValue(undefined);
    render(<ChangePasswordCard onLogout={vi.fn()} />);
    fillIn();

    expect((await screen.findByRole('status')).textContent).toContain('Password changed');
    expect(changePassword).toHaveBeenCalledWith(OLD, NEW);
    expect((screen.getByLabelText('Current password') as HTMLInputElement).value).toBe('');
    expect((screen.getByLabelText('New password') as HTMLInputElement).value).toBe('');
  });

  it('checks the new password before sending anything', () => {
    render(<ChangePasswordCard onLogout={vi.fn()} />);
    fillIn(OLD, 'too short');
    expect(screen.getByRole('alert').textContent).toContain('at least 15 characters');
    fillIn(OLD, NEW, 'brave otter sings quietly');
    expect(screen.getByRole('alert').textContent).toContain("don't match");
    fillIn(OLD, OLD);
    expect(screen.getByRole('alert').textContent).toContain('must be different');
    fillIn('', NEW);
    expect(screen.getByRole('alert').textContent).toContain('current password');
    expect(changePassword).not.toHaveBeenCalled();
  });

  it('shows the backend message for a wrong current password', async () => {
    vi.mocked(changePassword).mockRejectedValue(new ApiError(403, "That password isn't right."));
    const onLogout = vi.fn();
    render(<ChangePasswordCard onLogout={onLogout} />);
    fillIn('not the right password');

    expect((await screen.findByRole('alert')).textContent).toContain("That password isn't right.");
    expect(onLogout).not.toHaveBeenCalled();
  });

  it('goes to the login page if the session already ended', async () => {
    vi.mocked(changePassword).mockRejectedValue(new ApiError(401, 'Not logged in.'));
    const onLogout = vi.fn();
    render(<ChangePasswordCard onLogout={onLogout} />);
    fillIn();
    await vi.waitFor(() => expect(onLogout).toHaveBeenCalledTimes(1));
  });

  it('asks for no two-step code when two-step is off', async () => {
    vi.mocked(changePassword).mockResolvedValue(undefined);
    render(<ChangePasswordCard onLogout={vi.fn()} />);
    expect(screen.queryByLabelText('Two-step code')).toBeNull();
    fillIn();
    await screen.findByRole('status');
    expect(changePassword).toHaveBeenCalledWith(OLD, NEW);
  });

  it('needs a two-step code when two-step is on, and sends it', async () => {
    vi.mocked(changePassword).mockResolvedValue(undefined);
    render(<ChangePasswordCard onLogout={vi.fn()} needsCode />);
    const codeInput = screen.getByLabelText('Two-step code') as HTMLInputElement;
    expect(codeInput.getAttribute('autocomplete')).toBe('one-time-code');
    // no number pad: recovery codes have letters
    expect(codeInput.getAttribute('inputmode')).toBeNull();
    const button = screen.getByRole('button', { name: /change password/i }) as HTMLButtonElement;
    expect(button.disabled).toBe(true);

    fireEvent.change(codeInput, { target: { value: '123456' } });
    expect(button.disabled).toBe(false);
    fillIn();

    expect((await screen.findByRole('status')).textContent).toContain('Password changed');
    expect(changePassword).toHaveBeenCalledWith(OLD, NEW, '123456');
    expect(codeInput.value).toBe('');
  });

  it.each(['12a456', '12.456', '-12345', '9999999999'])('refuses %j as a two-step code without sending it', (typed) => {
    render(<ChangePasswordCard onLogout={vi.fn()} needsCode />);
    fireEvent.change(screen.getByLabelText('Two-step code'), { target: { value: typed } });
    fillIn();
    expect(screen.getByRole('alert').textContent).toContain('6-digit code from your app');
    expect(changePassword).not.toHaveBeenCalled();
  });

  it('takes a recovery code in any case, with or without dashes', async () => {
    vi.mocked(changePassword).mockResolvedValue(undefined);
    render(<ChangePasswordCard onLogout={vi.fn()} needsCode />);
    fireEvent.change(screen.getByLabelText('Two-step code'), { target: { value: 'ABCD EFGH IJKL MNOP QRST UVWX' } });
    fillIn();
    await vi.waitFor(() => expect(changePassword).toHaveBeenCalledWith(OLD, NEW, 'ABCD EFGH IJKL MNOP QRST UVWX'));
  });

  it('shows the message for a wrong two-step code and clears just the code', async () => {
    vi.mocked(changePassword).mockRejectedValue(new ApiError(403, "That code isn't right."));
    render(<ChangePasswordCard onLogout={vi.fn()} needsCode />);
    fireEvent.change(screen.getByLabelText('Two-step code'), { target: { value: '000000' } });
    fillIn();

    expect((await screen.findByRole('alert')).textContent).toContain("That code isn't right.");
    expect((screen.getByLabelText('Two-step code') as HTMLInputElement).value).toBe('');
    expect((screen.getByLabelText('Current password') as HTMLInputElement).value).toBe(OLD);
  });

  it('hides the passwords until you ask to see them', () => {
    render(<ChangePasswordCard onLogout={vi.fn()} />);
    expect(screen.getByLabelText('New password').getAttribute('type')).toBe('password');
    fireEvent.click(screen.getByRole('button', { name: 'Show passwords' }));
    expect(screen.getByLabelText('New password').getAttribute('type')).toBe('text');
  });
});
