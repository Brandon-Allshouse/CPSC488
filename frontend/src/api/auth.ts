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

/** Logs in. The backend sets the session cookie; this returns who logged in. */
export async function login(email: string, password: string): Promise<User> {
  const { user } = await request<{ user: User }>('/api/auth/login', {
    method: 'POST',
    body: JSON.stringify({ email, password }),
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
 * again even though there's a session, and ends every session of the account.
 */
export async function deleteAccount(password: string): Promise<void> {
  await request<void>('/api/me/account', {
    method: 'DELETE',
    body: JSON.stringify({ password }),
  });
}

/**
 * Changes the signed-in user's password. The backend checks the current password again, applies
 * the sign-up password rules to the new one, and signs the account out on every other device.
 */
export async function changePassword(currentPassword: string, newPassword: string): Promise<void> {
  await request<void>('/api/me/password', {
    method: 'PUT',
    body: JSON.stringify({ currentPassword, newPassword }),
  });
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
