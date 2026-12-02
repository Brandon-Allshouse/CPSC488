// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { login, register, verifyLoginCode } from '../api/auth';
import { ApiError } from '../api/client';
import LoginPage from './LoginPage';

vi.mock('../api/auth', () => ({ login: vi.fn(), register: vi.fn(), verifyLoginCode: vi.fn() }));
// The product panel beside the form loads the subject list; ProductPitch.test.tsx covers it.
vi.mock('../api/feed', () => ({ fetchTopics: vi.fn().mockResolvedValue([]) }));

const testUser = { id: 1, email: 'test@sru.edu', username: 'testuser', createdAt: '2026-10-05T00:00:00Z', admin: false };
const onAuthenticated = vi.fn();
const onGuest = vi.fn();

function type(label: string, value: string) {
  fireEvent.change(screen.getByLabelText(label), { target: { value } });
}

function submit(name: string) {
  fireEvent.click(screen.getByRole('button', { name }));
}

beforeEach(() => {
  vi.clearAllMocks();
  render(<LoginPage onAuthenticated={onAuthenticated} onGuest={onGuest} />);
});

afterEach(() => {
  cleanup();
});

describe('LoginPage', () => {
  it('starts on the login form', () => {
    expect(screen.getByText('Welcome back')).toBeTruthy();
    expect(screen.queryByLabelText('Username')).toBeNull();
  });

  it('shows the brain logo in the top-left corner', () => {
    expect(screen.getByRole('img', { name: 'BrainFeed brain logo' }).classList.contains('auth-logo')).toBe(true);
  });

  it('logs in and passes the user up', async () => {
    vi.mocked(login).mockResolvedValue({ user: testUser });
    type('Email', 'test@sru.edu');
    type('Password', 'simple test password');
    submit('Log in');

    await vi.waitFor(() => expect(onAuthenticated).toHaveBeenCalledWith(testUser));
    expect(login).toHaveBeenCalledWith('test@sru.edu', 'simple test password');
  });

  it('checks the email before sending anything', () => {
    type('Email', 'testuser');
    type('Password', 'simple test password');
    submit('Log in');

    expect(screen.getByRole('alert').textContent).toBe('Please enter a valid email address.');
    expect(login).not.toHaveBeenCalled();
  });

  it('does not apply the new password rules when logging in', async () => {
    // an account made under older rules should still be able to log in
    vi.mocked(login).mockResolvedValue({ user: testUser });
    type('Email', 'test@sru.edu');
    type('Password', 'short');
    submit('Log in');

    await vi.waitFor(() => expect(login).toHaveBeenCalled());
  });

  it('shows the error message from the backend', async () => {
    vi.mocked(login).mockRejectedValue(new ApiError(401, 'Incorrect email or password.'));
    type('Email', 'test@sru.edu');
    type('Password', 'wrong password here');
    submit('Log in');

    expect((await screen.findByRole('alert')).textContent).toBe('Incorrect email or password.');
    expect(onAuthenticated).not.toHaveBeenCalled();
  });

  it('can switch to sign up and back', () => {
    fireEvent.click(screen.getByRole('button', { name: 'Sign up' }));
    expect(screen.getByText('Create your account')).toBeTruthy();
    expect(screen.getByLabelText('Username')).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: 'Log in' }));
    expect(screen.getByText('Welcome back')).toBeTruthy();
  });

  it('clears the password when switching forms', () => {
    type('Password', 'simple test password');
    fireEvent.click(screen.getByRole('button', { name: 'Sign up' }));
    expect((screen.getByLabelText('Password') as HTMLInputElement).value).toBe('');
  });

  it('signs up with all the fields', async () => {
    vi.mocked(register).mockResolvedValue(testUser);
    fireEvent.click(screen.getByRole('button', { name: 'Sign up' }));
    type('Email', 'test@sru.edu');
    type('Username', 'testuser');
    type('Password', 'simple test password');
    type('Confirm password', 'simple test password');
    submit('Sign up');

    await vi.waitFor(() => expect(onAuthenticated).toHaveBeenCalledWith(testUser));
    expect(register).toHaveBeenCalledWith('test@sru.edu', 'testuser', 'simple test password');
  });

  it('will not sign up with a short password', () => {
    fireEvent.click(screen.getByRole('button', { name: 'Sign up' }));
    type('Email', 'test@sru.edu');
    type('Username', 'testuser');
    type('Password', 'too short');
    type('Confirm password', 'too short');
    submit('Sign up');

    expect(screen.getByRole('alert').textContent).toContain('at least 15 characters');
    expect(register).not.toHaveBeenCalled();
  });

  it('will not sign up when the passwords are different', () => {
    fireEvent.click(screen.getByRole('button', { name: 'Sign up' }));
    type('Email', 'test@sru.edu');
    type('Username', 'testuser');
    type('Password', 'simple test password');
    type('Confirm password', 'simple test passwurd');
    submit('Sign up');

    expect(screen.getByRole('alert').textContent).toBe('Passwords do not match.');
    expect(register).not.toHaveBeenCalled();
  });

  it('SHOW button reveals the password', () => {
    const password = screen.getByLabelText('Password') as HTMLInputElement;
    expect(password.type).toBe('password');
    fireEvent.click(screen.getByRole('button', { name: 'Show password' }));
    expect(password.type).toBe('text');
    fireEvent.click(screen.getByRole('button', { name: 'Hide password' }));
    expect(password.type).toBe('password');
  });

  it('continue as guest calls onGuest', () => {
    fireEvent.click(screen.getByRole('button', { name: 'Continue as guest' }));
    expect(onGuest).toHaveBeenCalled();
  });

  it('shows Please wait and blocks a second click while logging in', async () => {
    let finish: (result: { user: typeof testUser }) => void = () => {};
    vi.mocked(login).mockReturnValue(new Promise((resolve) => (finish = resolve)));
    type('Email', 'test@sru.edu');
    type('Password', 'correct horse battery staple');
    submit('Log in');

    const button = (await screen.findByRole('button', { name: 'Please wait…' })) as HTMLButtonElement;
    expect(button.disabled).toBe(true);
    finish({ user: testUser });
    await vi.waitFor(() => expect(onAuthenticated).toHaveBeenCalledWith(testUser));
    expect(login).toHaveBeenCalledTimes(1);
  });

  it('shows a readable message when the server cannot be reached', async () => {
    vi.mocked(login).mockRejectedValue(new ApiError(0, "Couldn't reach BrainFeed. Check your connection and try again."));
    type('Email', 'test@sru.edu');
    type('Password', 'correct horse battery staple');
    submit('Log in');

    expect((await screen.findByRole('alert')).textContent).toBe("Couldn't reach BrainFeed. Check your connection and try again.");
    // the form can be sent again once the error shows
    expect(screen.getByRole('button', { name: 'Log in' })).toBeTruthy();
  });

  describe('two-step verification', () => {
    async function passwordStep() {
      vi.mocked(login).mockResolvedValue({ mfaRequired: true });
      type('Email', 'test@sru.edu');
      type('Password', 'quiet lemon river walk');
      submit('Log in');
      await screen.findByText('Two-step verification');
    }

    it('asks for the code after the right password, without signing in yet', async () => {
      await passwordStep();
      expect(onAuthenticated).not.toHaveBeenCalled();
      const input = screen.getByLabelText('Code');
      expect(input.getAttribute('autocomplete')).toBe('one-time-code');
      expect(input.getAttribute('inputmode')).toBe('numeric');
      // the password isn't kept around for the next step
      expect(screen.queryByLabelText('Password')).toBeNull();
    });

    it('sends the code and passes the user up', async () => {
      vi.mocked(verifyLoginCode).mockResolvedValue(testUser);
      await passwordStep();
      type('Code', '123 456');
      submit('Verify');
      await vi.waitFor(() => expect(onAuthenticated).toHaveBeenCalledWith(testUser));
      expect(verifyLoginCode).toHaveBeenCalledWith('123456');
    });

    it('checks the code is 6 digits before sending it', async () => {
      await passwordStep();
      type('Code', '12345');
      submit('Verify');
      expect(screen.getByRole('alert').textContent).toBe('Enter the 6-digit code from your app.');
      expect(verifyLoginCode).not.toHaveBeenCalled();
    });

    it.each(['12a456', '12.456', '-12345', '1234567', '      '])('refuses %j as an app code without sending it', async (typed) => {
      await passwordStep();
      type('Code', typed);
      submit('Verify');
      expect(screen.getByRole('alert').textContent).toBe('Enter the 6-digit code from your app.');
      expect(verifyLoginCode).not.toHaveBeenCalled();
    });

    it('refuses a recovery code with the wrong shape, with an example of the right one', async () => {
      await passwordStep();
      fireEvent.click(screen.getByRole('button', { name: 'Lost your phone? Use a recovery code' }));
      type('Recovery code', 'abcd-1234');
      submit('Verify');
      expect(screen.getByRole('alert').textContent).toContain('abcd-efgh-ijkl-mnop-qrst-uvwx');
      expect(verifyLoginCode).not.toHaveBeenCalled();
    });

    it('takes a recovery code instead', async () => {
      vi.mocked(verifyLoginCode).mockResolvedValue(testUser);
      await passwordStep();
      fireEvent.click(screen.getByRole('button', { name: 'Lost your phone? Use a recovery code' }));
      const input = screen.getByLabelText('Recovery code');
      expect(input.getAttribute('inputmode')).toBe('text');
      expect(input.getAttribute('autocomplete')).toBe('one-time-code');
      type('Recovery code', 'abcd-efgh-ijkl-mnop-qrst-uvwx');
      submit('Verify');
      await vi.waitFor(() => expect(verifyLoginCode).toHaveBeenCalledWith('abcd-efgh-ijkl-mnop-qrst-uvwx'));
    });

    it('shows the backend message for a wrong code and clears it', async () => {
      vi.mocked(verifyLoginCode).mockRejectedValue(new ApiError(401, "That code isn't right."));
      await passwordStep();
      type('Code', '123456');
      submit('Verify');
      expect((await screen.findByRole('alert')).textContent).toBe("That code isn't right.");
      expect((screen.getByLabelText('Code') as HTMLInputElement).value).toBe('');
      expect(onAuthenticated).not.toHaveBeenCalled();
    });

    it('can start over from the password', async () => {
      await passwordStep();
      fireEvent.click(screen.getByRole('button', { name: 'Start over' }));
      expect(screen.getByText('Welcome back')).toBeTruthy();
      expect((screen.getByLabelText('Password') as HTMLInputElement).value).toBe('');
    });
  });
});
