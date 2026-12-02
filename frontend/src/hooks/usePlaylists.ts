import { useEffect, useState } from 'react';
import type { User } from '../api/auth';
import { isSessionExpired } from '../api/client';
import { fetchMyPlaylists, type Playlist } from '../api/playlists';

/**
 * The signed-in user's playlists, for every card's bookmark menu and for "Your videos". null
 * until loaded (and for guests); `error` is set if loading failed, and `retry` loads them again.
 */
export function usePlaylists(user: User | null, onLogout: () => void) {
  const [playlists, setPlaylists] = useState<Playlist[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  // Bumped by retry(), which runs the load below again.
  const [tries, setTries] = useState(0);

  useEffect(() => {
    if (!user) {
      setPlaylists(null);
      setError(null);
      return;
    }
    let cancelled = false;
    fetchMyPlaylists()
      .then((loaded) => {
        if (!cancelled) {
          setPlaylists(loaded);
          setError(null);
        }
      })
      .catch((err: unknown) => {
        // The feed's Save buttons stay hidden; "Your videos" shows the error instead of loading forever.
        if (cancelled) return;
        if (isSessionExpired(err)) {
          onLogout();
        } else {
          setError(err instanceof Error ? err.message : 'Could not load playlists.');
        }
      });
    return () => {
      cancelled = true;
    };
  }, [user, tries]);

  function retry() {
    setError(null);
    setTries((n) => n + 1);
  }

  // Makes a playlist change, then reloads the playlists so every Save button and "Your videos"
  // show the same thing. Errors are thrown on to whoever shows them (SaveMenu or YourVideosPage).
  async function change(work: () => Promise<unknown>) {
    try {
      await work();
    } catch (err) {
      if (isSessionExpired(err)) {
        onLogout();
        return;
      }
      // Part of it may have worked (playlist made, but adding the video failed), so reload anyway.
      fetchMyPlaylists().then(setPlaylists, () => {});
      throw err;
    }
    setPlaylists(await fetchMyPlaylists());
  }

  return { playlists, error, retry, change };
}
