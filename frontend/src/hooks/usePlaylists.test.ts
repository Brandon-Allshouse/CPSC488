// @vitest-environment jsdom
import { act, renderHook, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { fetchMyPlaylists, type Playlist } from '../api/playlists';
import { usePlaylists } from './usePlaylists';

vi.mock('../api/playlists', () => ({ fetchMyPlaylists: vi.fn() }));

const testUser = { id: 1, email: 'test@sru.edu', username: 'testuser', createdAt: '2026-10-05T00:00:00Z', admin: false };
const studyList: Playlist = { id: 7, name: 'Study list', watchLater: false, videos: [] };

afterEach(() => vi.resetAllMocks());

describe('usePlaylists', () => {
  it('loads nothing for a guest', () => {
    const { result } = renderHook(() => usePlaylists(null, vi.fn()));
    expect(result.current.playlists).toBeNull();
    expect(fetchMyPlaylists).not.toHaveBeenCalled();
  });

  it('shows the error and loads again on retry', async () => {
    vi.mocked(fetchMyPlaylists).mockRejectedValueOnce(new ApiError(500, 'The database is busy.')).mockResolvedValue([studyList]);
    const { result } = renderHook(() => usePlaylists(testUser, vi.fn()));
    await waitFor(() => expect(result.current.error).toBe('The database is busy.'));
    act(() => result.current.retry());
    await waitFor(() => expect(result.current.playlists).toEqual([studyList]));
    expect(result.current.error).toBeNull();
  });

  it('reloads after a failed change and passes the error on', async () => {
    vi.mocked(fetchMyPlaylists).mockResolvedValue([]);
    const { result } = renderHook(() => usePlaylists(testUser, vi.fn()));
    await waitFor(() => expect(result.current.playlists).toEqual([]));
    vi.mocked(fetchMyPlaylists).mockResolvedValue([studyList]);
    let caught: unknown;
    await act(async () => {
      await result.current.change(() => Promise.reject(new ApiError(400, 'Name taken.'))).catch((err: unknown) => {
        caught = err;
      });
    });
    expect(caught).toEqual(new ApiError(400, 'Name taken.'));
    await waitFor(() => expect(result.current.playlists).toEqual([studyList]));
  });

  it('logs out instead of showing an error when the session has ended', async () => {
    const onLogout = vi.fn();
    vi.mocked(fetchMyPlaylists).mockRejectedValue(new ApiError(401, 'Not logged in.'));
    const { result } = renderHook(() => usePlaylists(testUser, onLogout));
    await waitFor(() => expect(onLogout).toHaveBeenCalled());
    expect(result.current.error).toBeNull();
  });
});
