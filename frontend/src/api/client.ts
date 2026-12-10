// Shared fetch helper for every backend call. New API calls should go through request() so they
// get the same headers and error handling.

import { saveFile } from '@/lib/download';

/** ApiError.status when no answer came back at all (offline, or the server is down). */
export const NO_RESPONSE = 0;

/** The HTTP statuses the app reacts to on its own, by name instead of bare numbers. */
export const HttpStatus = {
  NoContent: 204,
  Unauthorized: 401,
  Forbidden: 403,
  NotFound: 404,
  Conflict: 409,
  TooManyRequests: 429,
} as const;

/**
 * A failed request. `message` is the backend's user-friendly error text (or one of ours), safe to
 * display. `status` is 0 when the server couldn't be reached at all.
 */
export class ApiError extends Error {
  constructor(
    public readonly status: number,
    message: string,
  ) {
    super(message);
  }
}

// Backend error messages are one short sentence. Anything longer isn't one of ours (say, a proxy
// that put a whole error page in the field), so it's not shown to the user.
const MAX_MESSAGE_LENGTH = 300;

/** Shown when the request never got an answer (offline, or the server is down). */
export const OFFLINE_MESSAGE = "Couldn't reach BrainFeed. Check your connection and try again.";

/**
 * Shown for a rate limit (429) that came without one of our messages, say from a proxy in front of
 * the backend. The backend's own 429s say the same thing in their own words.
 */
export const RATE_LIMITED_MESSAGE = 'Too many requests. Wait a minute and try again.';

/** True when the session is gone (401), so the caller should send the user back to log in. */
export function isSessionExpired(err: unknown): err is ApiError {
  return err instanceof ApiError && err.status === HttpStatus.Unauthorized;
}

/** True for a rate limit (429), whose message says how long to wait. */
export function isRateLimited(err: unknown): err is ApiError {
  return err instanceof ApiError && err.status === HttpStatus.TooManyRequests;
}

/**
 * The backend's own message when the request reached it (like a rate limit's "wait a minute"), or
 * undefined when it never got there, so the caller can show its own connection message instead.
 */
export function messageFromServer(err: unknown): string | undefined {
  return err instanceof ApiError && err.status !== NO_RESPONSE ? err.message : undefined;
}

/**
 * The message to show for a failed response: the backend's own {"error": "..."} when it has one
 * that's short enough to be ours, else `fallback`.
 */
function errorMessage(data: unknown, fallback: string): string {
  const raw = data && typeof data === 'object' && 'error' in data ? (data as { error: unknown }).error : undefined;
  const error = typeof raw === 'string' ? raw.trim() : '';
  return error && error.length <= MAX_MESSAGE_LENGTH ? error : fallback;
}

/**
 * Calls the backend and returns the parsed JSON, or throws ApiError. Paths are relative
 * ("/api/..."): in development Vite forwards them to the backend (see vite.config.ts), which
 * keeps the browser on a single origin so the session cookie is sent automatically.
 */
export async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const method = (init?.method ?? 'GET').toUpperCase();
  let res: Response;
  try {
    res = await fetchWith(path, method, init);
  } catch {
    // fetch only rejects when there's no response at all (offline, server gone). Its own messages,
    // like "Failed to fetch", mean nothing to users, so every page gets this one instead.
    throw new ApiError(NO_RESPONSE, OFFLINE_MESSAGE);
  }

  // 204 No Content (e.g. logout) has no body to parse.
  if (res.status === HttpStatus.NoContent) {
    return undefined as T;
  }

  // null if the body isn't JSON, e.g. the Vite proxy's error page when the backend isn't running.
  const data = await res.json().catch(() => null);
  if (!res.ok) {
    const fallback = res.status === HttpStatus.TooManyRequests ? RATE_LIMITED_MESSAGE : `Request failed (${res.status})`;
    throw new ApiError(res.status, errorMessage(data, fallback));
  }
  return data as T;
}

/**
 * Downloads a file (like a CSV export) and has the browser save it. Can't use request() because
 * the answer is a file, not JSON, but errors still come back as {"error": "..."} and become an
 * ApiError. `pickName` gets the Content-Disposition header and may return a safer name to use.
 */
export async function downloadFile(
  path: string,
  accept: string,
  fallbackName: string,
  pickName?: (contentDisposition: string) => string | undefined,
): Promise<void> {
  let res: Response;
  try {
    res = await fetch(path, { headers: { Accept: accept }, credentials: 'same-origin' });
  } catch {
    throw new ApiError(NO_RESPONSE, OFFLINE_MESSAGE);
  }
  if (!res.ok) {
    const data = await res.json().catch(() => null);
    throw new ApiError(res.status, errorMessage(data, `Download failed (${res.status})`));
  }
  const fileName = pickName?.(res.headers.get('Content-Disposition') ?? '') ?? fallbackName;
  saveFile(await res.blob(), fileName);
}

/** The fetch behind request(): same-origin cookies and the JSON headers the backend expects. */
function fetchWith(path: string, method: string, init?: RequestInit) {
  return fetch(path, {
    ...init,
    headers: {
      Accept: 'application/json',
      // Required on every non-GET request, even ones without a body (like logout): the backend
      // rejects writes without it as part of its CSRF protection (App.rejectCrossSiteWrites).
      ...(method !== 'GET' ? { 'Content-Type': 'application/json' } : {}),
      ...init?.headers,
    },
    // Set after the spread so no caller can turn it off or send the cookie cross-site. All /api
    // paths are same-origin, so 'include' would add nothing but risk.
    credentials: 'same-origin',
  });
}
