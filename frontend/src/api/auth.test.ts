import { afterEach, describe, expect, it, vi } from 'vitest';
import { changePassword, deleteAccount, fetchCurrentUser, login, logout, register, verifyLoginCode } from './auth';

const testUser = { id: 1, email: 'test@sru.edu', username: 'testuser', createdAt: '2026-10-05T00:00:00Z', admin: false };

// Swaps in a fake fetch that answers every request with this body, and returns it so the test
// can check what was sent. A 204 gets an empty body, like the real backend.
function fakeFetch(body: unknown, status = 200) {
  const fetchMock = vi.fn().mockResolvedValue(
    status === 204 ? new Response(null, { status }) : new Response(JSON.stringify(body), { status }),
  );
  vi.stubGlobal('fetch', fetchMock);
  return fetchMock;
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('auth api', () => {
  it('login posts the email and password and returns the user', async () => {
    const fetchMock = fakeFetch({ user: testUser });
    expect(await login('test@sru.edu', 'simple test password')).toEqual({ user: testUser });
    const [path, init] = fetchMock.mock.calls[0];
    expect(path).toBe('/api/auth/login');
    expect(init.method).toBe('POST');
    expect(JSON.parse(init.body)).toEqual({ email: 'test@sru.edu', password: 'simple test password' });
  });

  it('login says when a two-step code is needed', async () => {
    fakeFetch({ mfaRequired: true });
    expect(await login('test@sru.edu', 'quiet lemon river walk')).toEqual({ mfaRequired: true });
  });

  it('login refuses a reply with neither a user nor a code request', async () => {
    fakeFetch({});
    await expect(login('test@sru.edu', 'quiet lemon river walk')).rejects.toThrow('Something went wrong.');
  });

  it('verifyLoginCode posts the code and returns the user', async () => {
    const fetchMock = fakeFetch({ user: testUser });
    expect(await verifyLoginCode('123456')).toEqual(testUser);
    const [path, init] = fetchMock.mock.calls[0];
    expect(path).toBe('/api/auth/mfa');
    expect(init.method).toBe('POST');
    expect(init.headers['Content-Type']).toBe('application/json');
    expect(JSON.parse(init.body)).toEqual({ code: '123456' });
  });

  it('verifyLoginCode passes on the backend message for a wrong code', async () => {
    fakeFetch({ error: "That code isn't right." }, 401);
    await expect(verifyLoginCode('000000')).rejects.toThrow("That code isn't right.");
  });

  it('register posts the email, username and password', async () => {
    const fetchMock = fakeFetch({ user: testUser }, 201);
    expect(await register('test@sru.edu', 'testuser', 'simple test password')).toEqual(testUser);
    expect(JSON.parse(fetchMock.mock.calls[0][1].body)).toEqual({
      email: 'test@sru.edu',
      username: 'testuser',
      password: 'simple test password',
    });
  });

  it('logout posts to the logout endpoint', async () => {
    const fetchMock = fakeFetch(null, 204);
    await logout();
    expect(fetchMock.mock.calls[0][0]).toBe('/api/auth/logout');
    expect(fetchMock.mock.calls[0][1].method).toBe('POST');
  });

  it('deleteAccount sends the password in a JSON DELETE', async () => {
    const fetchMock = fakeFetch(null, 204);
    await deleteAccount('quiet lemon river walk');
    const [path, init] = fetchMock.mock.calls[0];
    expect(path).toBe('/api/me/account');
    expect(init.method).toBe('DELETE');
    // the CSRF rules need JSON on every write
    expect(init.headers['Content-Type']).toBe('application/json');
    expect(JSON.parse(init.body)).toEqual({ password: 'quiet lemon river walk' });
  });

  it('deleteAccount adds the two-step code only when there is one', async () => {
    const fetchMock = fakeFetch(null, 204);
    await deleteAccount('quiet lemon river walk', ' 123456 ');
    expect(JSON.parse(fetchMock.mock.calls[0][1].body)).toEqual({ password: 'quiet lemon river walk', code: '123456' });
    await deleteAccount('quiet lemon river walk', '  ');
    expect(JSON.parse(fetchMock.mock.calls[1][1].body)).toEqual({ password: 'quiet lemon river walk' });
  });

  it('changePassword sends both passwords, plus the code only when given', async () => {
    const fetchMock = fakeFetch(null, 204);
    await changePassword('quiet lemon river walk', 'brave otter sings loudly');
    const [path, init] = fetchMock.mock.calls[0];
    expect(path).toBe('/api/me/password');
    expect(init.method).toBe('PUT');
    expect(JSON.parse(init.body)).toEqual({ currentPassword: 'quiet lemon river walk', newPassword: 'brave otter sings loudly' });
    await changePassword('quiet lemon river walk', 'brave otter sings loudly', 'abcd-efgh');
    expect(JSON.parse(fetchMock.mock.calls[1][1].body)).toEqual({
      currentPassword: 'quiet lemon river walk',
      newPassword: 'brave otter sings loudly',
      code: 'abcd-efgh',
    });
  });

  it('deleteAccount passes on the backend message for a wrong password', async () => {
    fakeFetch({ error: "That password isn't right." }, 403);
    await expect(deleteAccount('not the right password')).rejects.toThrow("That password isn't right.");
  });

  it('fetchCurrentUser returns the user when logged in', async () => {
    fakeFetch({ user: testUser });
    expect(await fetchCurrentUser()).toEqual(testUser);
  });

  it('fetchCurrentUser returns null when not logged in', async () => {
    fakeFetch({ error: 'Not logged in.' }, 401);
    expect(await fetchCurrentUser()).toBeNull();
  });

  it('fetchCurrentUser still throws for other errors', async () => {
    fakeFetch({ error: 'Something went wrong on our end.' }, 500);
    await expect(fetchCurrentUser()).rejects.toThrow('Something went wrong on our end.');
  });
});
