// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { disableMfa, enableMfa, fetchMfaStatus, regenerateRecoveryCodes, startMfaSetup } from '../api/mfa';
import TwoStepCard, { groupSecret } from './TwoStepCard';

vi.mock('../api/mfa', () => ({
  fetchMfaStatus: vi.fn(),
  startMfaSetup: vi.fn(),
  enableMfa: vi.fn(),
  regenerateRecoveryCodes: vi.fn(),
  disableMfa: vi.fn(),
}));

const PASSWORD = 'quiet lemon river walk';
const SECRET = 'GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ';
const CODES = Array.from({ length: 10 }, (_, i) => `abcd-efgh-ijkl-mnop-qrst-uvw${'abcdefghij'[i]}`);

afterEach(() => {
  cleanup();
  vi.resetAllMocks();
});

function type(label: string, value: string) {
  fireEvent.change(screen.getByLabelText(label), { target: { value } });
}

function click(name: string) {
  fireEvent.click(screen.getByRole('button', { name }));
}

async function renderWith(enabled: boolean, recoveryCodesLeft = enabled ? 10 : 0, onLogout = vi.fn()) {
  vi.mocked(fetchMfaStatus).mockResolvedValue({ enabled, recoveryCodesLeft });
  render(<TwoStepCard onLogout={onLogout} />);
  await screen.findByText(enabled ? /^On\./ : /^Off\./);
  return onLogout;
}

describe('TwoStepCard', () => {
  it('groups the secret in fours for typing', () => {
    expect(groupSecret(SECRET)).toBe('GEZD GNBV GY3T QOJQ GEZD GNBV GY3T QOJQ');
    expect(groupSecret('ABCDE')).toBe('ABCD E');
  });

  it('sets up with the password, a QR code and the first code, then shows recovery codes once', async () => {
    vi.mocked(startMfaSetup).mockResolvedValue({ secret: SECRET, uri: 'otpauth://totp/x', qr: { size: 2, rows: ['10', '01'] } });
    vi.mocked(enableMfa).mockResolvedValue(CODES);
    await renderWith(false);

    click('Set up');
    type('Current password', PASSWORD);
    click('Continue');
    expect(await screen.findByRole('img', { name: 'QR code for your authenticator app' })).toBeTruthy();
    expect(startMfaSetup).toHaveBeenCalledWith(PASSWORD);
    expect(screen.getByTestId('mfa-secret').textContent).toBe(groupSecret(SECRET));

    const codeInput = screen.getByLabelText('6-digit code from the app');
    expect(codeInput.getAttribute('autocomplete')).toBe('one-time-code');
    expect(codeInput.getAttribute('inputmode')).toBe('numeric');
    type('6-digit code from the app', '123456');
    click('Turn on');

    const saved = await screen.findByRole('status');
    expect(saved.textContent).toContain("won't see them again");
    // turning it on ends every other session, and the card says so
    expect(saved.textContent).toContain('Your other devices were signed out.');
    expect(enableMfa).toHaveBeenCalledWith('123456');
    const list = screen.getByRole('list', { name: 'Recovery codes' });
    expect(list.querySelectorAll('li')).toHaveLength(10);
    expect(list.textContent).toContain(CODES[0]);

    click('I saved them');
    expect(screen.getByText('On. 10 of 10 recovery codes left.')).toBeTruthy();
    expect(screen.queryByRole('list', { name: 'Recovery codes' })).toBeNull();
  });

  it('tells the page whether it is on: after loading, turning on and turning off', async () => {
    vi.mocked(fetchMfaStatus).mockResolvedValue({ enabled: false, recoveryCodesLeft: 0 });
    vi.mocked(startMfaSetup).mockResolvedValue({ secret: SECRET, uri: 'otpauth://totp/x', qr: { size: 1, rows: ['1'] } });
    vi.mocked(enableMfa).mockResolvedValue(CODES);
    vi.mocked(disableMfa).mockResolvedValue(undefined);
    const onEnabledChange = vi.fn();
    render(<TwoStepCard onLogout={vi.fn()} onEnabledChange={onEnabledChange} />);
    await screen.findByText(/^Off\./);
    // reported from an effect, which can run just after the text shows
    await vi.waitFor(() => expect(onEnabledChange.mock.calls).toEqual([[false]]));

    click('Set up');
    type('Current password', PASSWORD);
    click('Continue');
    await screen.findByLabelText('6-digit code from the app');
    type('6-digit code from the app', '123456');
    click('Turn on');
    await screen.findByRole('list', { name: 'Recovery codes' });
    await vi.waitFor(() => expect(onEnabledChange).toHaveBeenLastCalledWith(true));

    click('I saved them');
    click('Turn off');
    type('Current password', PASSWORD);
    type('Code from your app, or a recovery code', '654321');
    click('Turn off');
    await screen.findByRole('button', { name: 'Set up' });
    await vi.waitFor(() => expect(onEnabledChange.mock.calls).toEqual([[false], [true], [false]]));
  });

  it('checks the setup code is 6 digits before sending it', async () => {
    vi.mocked(startMfaSetup).mockResolvedValue({ secret: SECRET, uri: 'otpauth://totp/x', qr: { size: 1, rows: ['1'] } });
    await renderWith(false);
    click('Set up');
    type('Current password', PASSWORD);
    click('Continue');
    await screen.findByLabelText('6-digit code from the app');
    type('6-digit code from the app', '12a456');
    click('Turn on');
    expect(screen.getByRole('alert').textContent).toBe('Enter the 6-digit code from your app.');
    expect(enableMfa).not.toHaveBeenCalled();
  });

  it('shows the backend message for a wrong password or code', async () => {
    vi.mocked(startMfaSetup).mockRejectedValue(new ApiError(403, "That password isn't right."));
    await renderWith(false);
    click('Set up');
    click('Continue');
    expect(screen.getByRole('alert').textContent).toBe('Enter your current password.');
    type('Current password', 'not the right password');
    click('Continue');
    expect((await screen.findByRole('alert')).textContent).toBe("That password isn't right.");
  });

  it('turns it off with the password and a code', async () => {
    vi.mocked(disableMfa).mockResolvedValue(undefined);
    await renderWith(true);
    click('Turn off');
    type('Current password', PASSWORD);
    const code = screen.getByLabelText('Code from your app, or a recovery code');
    expect(code.getAttribute('autocomplete')).toBe('one-time-code');
    type('Code from your app, or a recovery code', '654321');
    click('Turn off');

    expect((await screen.findByRole('status')).textContent).toBe('Two-step verification is off.');
    expect(disableMfa).toHaveBeenCalledWith(PASSWORD, '654321');
    expect(screen.getByRole('button', { name: 'Set up' })).toBeTruthy();
  });

  it('needs both the password and a code to turn it off', async () => {
    await renderWith(true);
    click('Turn off');
    type('Current password', PASSWORD);
    click('Turn off');
    expect(screen.getByRole('alert').textContent).toBe('Enter your password and a code.');
    expect(disableMfa).not.toHaveBeenCalled();
  });

  it.each(['12.456', '-123456', '1234567', 'not-a-code'])('refuses %j to turn it off, without sending it', async (typed) => {
    await renderWith(true);
    click('Turn off');
    type('Current password', PASSWORD);
    type('Code from your app, or a recovery code', typed);
    click('Turn off');
    expect(screen.getByRole('alert').textContent).toContain('6-digit code from your app');
    expect(disableMfa).not.toHaveBeenCalled();
  });

  it('keeps it on and says why when the code is wrong', async () => {
    vi.mocked(disableMfa).mockRejectedValue(new ApiError(403, "That code isn't right."));
    await renderWith(true);
    click('Turn off');
    type('Current password', PASSWORD);
    type('Code from your app, or a recovery code', '000000');
    click('Turn off');
    expect((await screen.findByRole('alert')).textContent).toBe("That code isn't right.");
  });

  it('gets new recovery codes with the password and a code', async () => {
    vi.mocked(regenerateRecoveryCodes).mockResolvedValue(CODES);
    await renderWith(true, 2);
    expect(screen.getByText(/running low/)).toBeTruthy();
    click('New recovery codes');
    type('Current password', PASSWORD);
    type('Code from your app, or a recovery code', '123456');
    click('Get new codes');
    expect(await screen.findByRole('list', { name: 'Recovery codes' })).toBeTruthy();
    expect(regenerateRecoveryCodes).toHaveBeenCalledWith(PASSWORD, '123456');
    // new codes don't sign anyone out, so that line is only for turning it on
    expect(screen.getByRole('status').textContent).not.toContain('signed out');
    click('I saved them');
    expect(screen.getByText('On. 10 of 10 recovery codes left.')).toBeTruthy();
  });

  it('renders recovery codes and the secret as plain text', async () => {
    vi.mocked(startMfaSetup).mockResolvedValue({ secret: '<b>X</b>', uri: 'otpauth://totp/x', qr: { size: 1, rows: ['1'] } });
    vi.mocked(enableMfa).mockResolvedValue(['<img src=x onerror=alert(1)>']);
    await renderWith(false);
    click('Set up');
    type('Current password', PASSWORD);
    click('Continue');
    await screen.findByTestId('mfa-secret');
    expect(document.querySelector('b')).toBeNull();
    type('6-digit code from the app', '123456');
    click('Turn on');
    await screen.findByRole('list', { name: 'Recovery codes' });
    expect(document.querySelector('img[src="x"]')).toBeNull();
  });

  it('goes to the login page if the session already ended', async () => {
    vi.mocked(fetchMfaStatus).mockRejectedValue(new ApiError(401, 'Not logged in.'));
    const onLogout = vi.fn();
    render(<TwoStepCard onLogout={onLogout} />);
    await vi.waitFor(() => expect(onLogout).toHaveBeenCalledTimes(1));
  });

  it('shows a message if the status fails to load', async () => {
    vi.mocked(fetchMfaStatus).mockRejectedValue(new ApiError(0, "Couldn't reach BrainFeed. Check your connection and try again."));
    render(<TwoStepCard onLogout={vi.fn()} />);
    expect((await screen.findByRole('alert')).textContent).toContain("Couldn't reach BrainFeed");
  });

  it('loads the status again from Try again after a failed load', async () => {
    vi.mocked(fetchMfaStatus)
      .mockRejectedValueOnce(new ApiError(0, "Couldn't reach BrainFeed. Check your connection and try again."))
      .mockResolvedValueOnce({ enabled: false, recoveryCodesLeft: 0 });
    render(<TwoStepCard onLogout={vi.fn()} />);
    await screen.findByRole('alert');
    fireEvent.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByRole('button', { name: 'Set up' })).toBeTruthy();
    expect(screen.queryByRole('alert')).toBeNull();
    expect(fetchMfaStatus).toHaveBeenCalledTimes(2);
  });

  it('sends only one request on a double click', async () => {
    let finish: (codes: string[]) => void = () => {};
    vi.mocked(regenerateRecoveryCodes).mockReturnValue(new Promise((resolve) => (finish = resolve)));
    await renderWith(true);
    click('New recovery codes');
    type('Current password', PASSWORD);
    type('Code from your app, or a recovery code', '123456');
    const button = screen.getByRole('button', { name: 'Get new codes' });
    fireEvent.click(button);
    fireEvent.click(button);
    finish(CODES);
    await screen.findByRole('list', { name: 'Recovery codes' });
    expect(regenerateRecoveryCodes).toHaveBeenCalledTimes(1);
  });
});
