// Typed wrappers around the backend's /api/auth endpoints (see the README's "Auth API" table).

import { ApiError, request } from './client';

// Matches User.java on the backend.
export interface User {
  id: number;
  email: string;
  username: string;
  createdAt: string;
  // Only decides whether the Admin menu item shows. The backend checks it again on every admin
  // request, so changing it in the browser doesn't give anyone admin access.
  admin: boolean;
}

/**
 * What a right password leads to: signed in, or (with two-step verification on) a code to enter
 * next. In the second case there's no session yet, only a 5-minute HttpOnly cookie for the code step.
 */
export type LoginResult = { user: User } | { mfaRequired: true };

/** Logs in. The backend sets the session cookie, or asks for a two-step code first. */
export async function login(email: string, password: string): Promise<LoginResult> {
  const data = await request<{ user?: User; mfaRequired?: boolean }>('/api/auth/login', {
    method: 'POST',
    body: JSON.stringify({ email, password }),
  });
  if (data.mfaRequired === true) {
    return { mfaRequired: true };
  }
  if (!data.user) {
    throw new ApiError(500, 'Something went wrong.');
  }
  return { user: data.user };
}

/**
 * The second step of logging in: a 6-digit code from the authenticator app or a recovery code.
 * Only works within 5 minutes of the right password, in the same browser.
 */
export async function verifyLoginCode(code: string): Promise<User> {
  const { user } = await request<{ user: User }>('/api/auth/mfa', {
    method: 'POST',
    body: JSON.stringify({ code }),
  });
  return user;
}

/** Makes a new account and logs it in. */
export async function register(email: string, username: string, password: string): Promise<User> {
  const { user } = await request<{ user: User }>('/api/auth/register', {
    method: 'POST',
    body: JSON.stringify({ email, username, password }),
  });
  return user;
}

/** Ends this session on the server and clears the cookie. */
export async function logout(): Promise<void> {
  await request<void>('/api/auth/logout', { method: 'POST' });
}

/**
 * Deletes the signed-in account and everything in it, for good. The backend asks for the password
 * again even though there's a session, and ends every session of the account. With two-step
 * verification on it also needs `code`: one from the authenticator app or a recovery code.
 */
export async function deleteAccount(password: string, code?: string): Promise<void> {
  await request<void>('/api/me/account', {
    method: 'DELETE',
    body: JSON.stringify({ password, ...withCode(code) }),
  });
}

/**
 * Changes the signed-in user's password. The backend checks the current password again, applies
 * the sign-up password rules to the new one, and signs the account out on every other device.
 * With two-step verification on it also needs `code` (from the app, or a recovery code).
 */
export async function changePassword(currentPassword: string, newPassword: string, code?: string): Promise<void> {
  await request<void>('/api/me/password', {
    method: 'PUT',
    body: JSON.stringify({ currentPassword, newPassword, ...withCode(code) }),
  });
}

/** `{ code }` only when there is one, so accounts without two-step send just the passwords. */
function withCode(code?: string): { code?: string } {
  const trimmed = code?.trim();
  return trimmed ? { code: trimmed } : {};
}

/** Changes the signed-in user's username (needs their password). Returns the updated user. */
export async function changeUsername(username: string, password: string): Promise<User> {
  const { user } = await request<{ user: User }>('/api/me/username', {
    method: 'PUT',
    body: JSON.stringify({ username, password }),
  });
  return user;
}

/** Returns the logged-in user, or null if there's no valid session. */
export async function fetchCurrentUser(): Promise<User | null> {
  try {
    const { user } = await request<{ user: User }>('/api/auth/me');
    return user;
  } catch (e) {
    if (e instanceof ApiError && e.status === 401) {
      return null;
    }
    throw e;
  }
}
