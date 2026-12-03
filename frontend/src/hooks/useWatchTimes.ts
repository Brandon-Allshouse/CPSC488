import { useEffect, useState } from 'react';
import type { User } from '../api/auth';
import { fetchWatchHistory, recordWatch } from '../api/history';
import { HISTORY_LIMIT } from '@/lib/activity';
import { useStableCallback } from '@/lib/useStableCallback';

export interface WatchTime {
  youtubeId: string;
  watchedAt: string;
}

/**
 * When the signed-in user's recent videos were watched, for "Today" in the sidebar, and
 * `recordPlay` to add one when play is pressed. watchTimes is null until loaded; if loading fails
 * it stays null and the sidebar shows a dash.
 */
export function useWatchTimes(user: User | null) {
  const [watchTimes, setWatchTimes] = useState<WatchTime[] | null>(null);
  const [historyLimit, setHistoryLimit] = useState(HISTORY_LIMIT);

  useEffect(() => {
    if (!user) return;
    let cancelled = false;
    fetchWatchHistory()
      .then((history) => {
        if (!cancelled) {
          setWatchTimes(history.videos);
          setHistoryLimit(history.limit);
        }
      })
      .catch(() => undefined);
    return () => {
      cancelled = true;
    };
  }, [user]);

  // Saved in the background: if it fails, the video still plays and the history just misses it.
  // Stable, since it's passed to every VideoCard.
  const recordPlay = useStableCallback((youtubeId: string) => {
    if (!user) return;
    recordWatch(youtubeId)
      .then(() =>
        // Same as the backend: a rewatched video moves to the top instead of counting twice.
        setWatchTimes((current) => [
          { youtubeId, watchedAt: new Date().toISOString() },
          ...(current ?? []).filter((watched) => watched.youtubeId !== youtubeId),
        ]),
      )
      .catch(() => undefined);
  });

  // The Watch history page passes the list it shows (after loading, removing or clearing), since
  // the feed stays mounted behind it and "Today" in the sidebar would otherwise keep old numbers.
  const syncWatchTimes = useStableCallback((videos: WatchTime[]) => {
    if (user) setWatchTimes(videos.map(({ youtubeId, watchedAt }) => ({ youtubeId, watchedAt })));
  });

  return { watchTimes, historyLimit, recordPlay, syncWatchTimes };
}
