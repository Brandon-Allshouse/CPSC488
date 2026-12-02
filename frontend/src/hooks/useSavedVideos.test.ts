// @vitest-environment jsdom
import { act, renderHook, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { fetchSavedVideos, removeSavedVideo, saveVideo } from '../api/savedVideos';
import { useSavedVideos } from './useSavedVideos';

vi.mock('../api/savedVideos', () => ({ fetchSavedVideos: vi.fn(), saveVideo: vi.fn(), removeSavedVideo: vi.fn() }));

const testUser = { id: 1, email: 'test@sru.edu', username: 'testuser', createdAt: '2026-10-05T00:00:00Z', admin: false };
const video = { youtubeId: 'dQw4w9WgXcQ', title: 'Intro to Cells', channelTitle: 'Bio Club' };

afterEach(() => vi.resetAllMocks());

describe('useSavedVideos', () => {
  it('saves a video, then takes it out again', async () => {
    vi.mocked(fetchSavedVideos).mockResolvedValue([]);
    vi.mocked(saveVideo).mockResolvedValue(undefined);
    vi.mocked(removeSavedVideo).mockResolvedValue(undefined);
    const { result } = renderHook(() => useSavedVideos(testUser, vi.fn()));
    await waitFor(() => expect(fetchSavedVideos).toHaveBeenCalled());

    await act(() => result.current.toggleSaved(video));
    expect(result.current.savedIds.has(video.youtubeId)).toBe(true);
    await act(() => result.current.toggleSaved(video));
    expect(result.current.savedIds.has(video.youtubeId)).toBe(false);
    expect(removeSavedVideo).toHaveBeenCalledWith(video.youtubeId);
  });

  it('keeps the bookmark as it was and passes the error on when saving fails', async () => {
    const onLogout = vi.fn();
    vi.mocked(fetchSavedVideos).mockResolvedValue([]);
    vi.mocked(saveVideo).mockRejectedValue(new ApiError(401, 'Not logged in.'));
    const { result } = renderHook(() => useSavedVideos(testUser, onLogout));
    await expect(act(() => result.current.toggleSaved(video))).rejects.toThrow('Not logged in.');
    expect(result.current.savedIds.size).toBe(0);
    expect(onLogout).toHaveBeenCalled();
  });

  it('does nothing for a guest', async () => {
    const { result } = renderHook(() => useSavedVideos(null, vi.fn()));
    await act(() => result.current.toggleSaved(video));
    expect(saveVideo).not.toHaveBeenCalled();
    expect(fetchSavedVideos).not.toHaveBeenCalled();
  });
});
