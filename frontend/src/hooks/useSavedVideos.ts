import { useEffect, useState } from 'react';
import type { User } from '../api/auth';
import { isSessionExpired } from '../api/client';
import type { FeedVideo } from '../api/feed';
import { fetchSavedVideos, removeSavedVideo, saveVideo } from '../api/savedVideos';
import { useStableCallback } from '@/lib/useStableCallback';

/** A copy of the set with the id added or taken out (state sets must be replaced, not changed). */
function withId(ids: Set<string>, youtubeId: string, present: boolean): Set<string> {
  const next = new Set(ids);
  if (present) next.add(youtubeId);
  else next.delete(youtubeId);
  return next;
}

/**
 * Which videos are in the signed-in user's Study notebook, so each card's bookmark shows it, plus
 * the two ways to change that. Errors are thrown on so the save menu or "Your videos" can show them.
 */
export function useSavedVideos(user: User | null, onLogout: () => void) {
  const [savedIds, setSavedIds] = useState<Set<string>>(new Set());

  useEffect(() => {
    if (!user) {
      setSavedIds(new Set());
      return;
    }
    let cancelled = false;
    fetchSavedVideos()
      .then((saved) => {
        if (!cancelled) setSavedIds(new Set(saved.map((video) => video.youtubeId)));
      })
      .catch(() => {
        // The feed still works even if saved videos fail to load.
        if (!cancelled) setSavedIds(new Set());
      });
    return () => {
      cancelled = true;
    };
  }, [user]);

  // Adds the video to the Study notebook, or takes it out if it's already there. Stable, since
  // it's passed to every VideoCard.
  const toggleSaved = useStableCallback(async (video: FeedVideo) => {
    if (!user) return;
    const save = !savedIds.has(video.youtubeId);
    try {
      await (save ? saveVideo(video.youtubeId) : removeSavedVideo(video.youtubeId));
      setSavedIds((current) => withId(current, video.youtubeId, save));
    } catch (err) {
      if (isSessionExpired(err)) onLogout();
      // The save menu shows this error. A failed save must not stop feed pagination.
      throw err;
    }
  });

  // Used by Your videos so removing a notebook entry also updates the feed bookmark.
  async function removeNotebookVideo(youtubeId: string) {
    await removeSavedVideo(youtubeId);
    setSavedIds((current) => withId(current, youtubeId, false));
  }

  return { savedIds, toggleSaved, removeNotebookVideo };
}
