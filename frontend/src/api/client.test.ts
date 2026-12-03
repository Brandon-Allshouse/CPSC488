import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  ApiError,
  downloadFile,
  isRateLimited,
  isSessionExpired,
  messageFromServer,
  NO_RESPONSE,
  OFFLINE_MESSAGE,
  RATE_LIMITED_MESSAGE,
  request,
} from './client';
import { saveFile } from '@/lib/download';

vi.mock('@/lib/download', () => ({ saveFile: vi.fn() }));

// replaces the browser's fetch with one that always returns `response`
function fakeFetch(response: Response) {
  const fetchMock = vi.fn().mockResolvedValue(response);
  vi.stubGlobal('fetch', fetchMock);
  return fetchMock;
}

// A JSON reply the way the backend sends one, Content-Type included.
function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('request', () => {
  it('returns the JSON the backend sent', async () => {
    fakeFetch(json({ status: 'ok' }));
    expect(await request('/api/health')).toEqual({ status: 'ok' });
  });

  it('does not send Content-Type on GET requests', async () => {
    const fetchMock = fakeFetch(json({}));
    await request('/api/health');
    const [, init] = fetchMock.mock.calls[0];
    expect(init.headers).not.toHaveProperty('Content-Type');
    expect(init.credentials).toBe('same-origin');
  });

  it('sends Content-Type: application/json on POST and PUT, which the backend needs for CSRF protection', async () => {
    const fetchMock = fakeFetch(json({}));
    await request('/api/auth/logout', { method: 'POST' });
    await request('/api/me/interests', { method: 'put', body: '{}' });
    expect(fetchMock.mock.calls[0][1].headers['Content-Type']).toBe('application/json');
    expect(fetchMock.mock.calls[1][1].headers['Content-Type']).toBe('application/json');
  });

  it('returns nothing for 204 No Content', async () => {
    fakeFetch(new Response(null, { status: 204 }));
    expect(await request('/api/auth/logout', { method: 'POST' })).toBeUndefined();
  });

  it('throws an ApiError with the backend message when the request fails', async () => {
    fakeFetch(json({ error: 'Incorrect email or password.' }, 401));
    const error = await request<never>('/api/auth/login').catch((e: ApiError) => e);
    expect(error).toBeInstanceOf(ApiError);
    expect(error.status).toBe(401);
    expect(error.message).toBe('Incorrect email or password.');
  });

  it('uses a general message when the error is not JSON (like when the backend is down)', async () => {
    fakeFetch(new Response('<html>Bad Gateway</html>', { status: 502 }));
    const error = await request<never>('/api/feed').catch((e: ApiError) => e);
    expect(error.message).toBe('Request failed (502)');
  });

  it("shows the backend's own message for a rate limit", async () => {
    fakeFetch(json({ error: "You're making changes very fast. Wait a minute and try again." }, 429));
    const error = await request<never>('/api/me/interests', { method: 'PUT', body: '{}' }).catch((e: ApiError) => e);
    expect(error.status).toBe(429);
    expect(error.message).toBe("You're making changes very fast. Wait a minute and try again.");
  });

  it('says to wait a minute when a 429 comes without one of our messages', async () => {
    fakeFetch(new Response('Too Many Requests', { status: 429 }));
    const error = await request<never>('/api/feed').catch((e: ApiError) => e);
    expect(error.status).toBe(429);
    expect(error.message).toBe(RATE_LIMITED_MESSAGE);
  });

  it('shows a plain message instead of "Failed to fetch" when the server cannot be reached', async () => {
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new TypeError('Failed to fetch')));
    const error = await request<never>('/api/feed').catch((e: ApiError) => e);
    expect(error).toBeInstanceOf(ApiError);
    expect(error.status).toBe(0);
    expect(error.message).toBe(OFFLINE_MESSAGE);
  });

  it('does not show a huge error field, since that is not one of our messages', async () => {
    fakeFetch(json({ error: 'x'.repeat(5000) }, 500));
    const error = await request<never>('/api/feed').catch((e: ApiError) => e);
    expect(error.message).toBe('Request failed (500)');
  });

  it('uses the general message when the error field is not text', async () => {
    fakeFetch(json({ error: { stack: 'at Server.java:12' } }, 500));
    const error = await request<never>('/api/feed').catch((e: ApiError) => e);
    expect(error.message).toBe('Request failed (500)');
  });

  it('always sends credentials same-origin, even if a caller asks for include', async () => {
    const fetchMock = fakeFetch(json({}));
    await request('/api/health', { credentials: 'include' });
    expect(fetchMock.mock.calls[0][1].credentials).toBe('same-origin');
  });

  it('sends Content-Type on DELETE too, so the CSRF check passes for removals', async () => {
    const fetchMock = fakeFetch(new Response(null, { status: 204 }));
    await request('/api/me/watch-history', { method: 'DELETE' });
    expect(fetchMock.mock.calls[0][1].headers['Content-Type']).toBe('application/json');
    expect(fetchMock.mock.calls[0][1].headers.Accept).toBe('application/json');
  });
});

describe('error helpers', () => {
  it('knows an expired session and a rate limit by their status', () => {
    expect(isSessionExpired(new ApiError(401, 'Not logged in.'))).toBe(true);
    expect(isSessionExpired(new ApiError(403, 'Admins only.'))).toBe(false);
    expect(isSessionExpired(new Error('401'))).toBe(false);
    expect(isRateLimited(new ApiError(429, 'Slow down.'))).toBe(true);
    expect(isRateLimited(new ApiError(500, 'Oops.'))).toBe(false);
  });

  it("gives the backend's message only when the request reached it", () => {
    expect(messageFromServer(new ApiError(429, 'Wait a minute.'))).toBe('Wait a minute.');
    expect(messageFromServer(new ApiError(NO_RESPONSE, OFFLINE_MESSAGE))).toBeUndefined();
    expect(messageFromServer(new Error('Failed to fetch'))).toBeUndefined();
  });
});

describe('downloadFile', () => {
  afterEach(() => vi.mocked(saveFile).mockReset());

  function csv(headers: Record<string, string> = {}, status = 200) {
    return new Response('a,b\n1,2\n', { status, headers: { 'Content-Type': 'text/csv', ...headers } });
  }

  it('saves the file under the name the caller picks from the header', async () => {
    const fetchMock = fakeFetch(csv({ 'Content-Disposition': 'attachment; filename="log-2026.csv"' }));
    await downloadFile('/api/x/export', 'text/csv', 'fallback.csv', (header) => /filename="([a-z0-9.-]+)"/.exec(header)?.[1]);
    expect(fetchMock.mock.calls[0][1]).toMatchObject({ headers: { Accept: 'text/csv' }, credentials: 'same-origin' });
    expect(vi.mocked(saveFile).mock.calls[0][1]).toBe('log-2026.csv');
  });

  it('uses the fallback name when the header has none we trust', async () => {
    fakeFetch(csv({ 'Content-Disposition': 'attachment; filename="../../evil.exe"' }));
    await downloadFile('/api/x/export', 'text/csv', 'fallback.csv', (header) => /filename="([a-z0-9.-]+)"/.exec(header)?.[1]);
    expect(vi.mocked(saveFile).mock.calls[0][1]).toBe('fallback.csv');
  });

  it("throws the backend's message, or a plain one when it is too long to be ours", async () => {
    fakeFetch(json({ error: 'Admins only.' }, 403));
    await expect(downloadFile('/api/x/export', 'text/csv', 'f.csv')).rejects.toEqual(new ApiError(403, 'Admins only.'));
    fakeFetch(json({ error: 'x'.repeat(301) }, 500));
    await expect(downloadFile('/api/x/export', 'text/csv', 'f.csv')).rejects.toEqual(new ApiError(500, 'Download failed (500)'));
    expect(saveFile).not.toHaveBeenCalled();
  });

  it('says the server could not be reached when fetch itself fails', async () => {
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new TypeError('Failed to fetch')));
    await expect(downloadFile('/api/x/export', 'text/csv', 'f.csv')).rejects.toEqual(new ApiError(NO_RESPONSE, OFFLINE_MESSAGE));
  });
});
