import { useEffect, useRef, useState } from 'react';
import type { User } from '../api/auth';
import { isSessionExpired } from '../api/client';
import { fetchMyVideoFeedback, saveMyVideoFeedback, type VideoFeedback } from '../api/feed';
import { clearGuestVotes, guestVotesById, loadGuestVotes, saveGuestVote } from '@/lib/guestVotes';
import { useStableCallback } from '@/lib/useStableCallback';

/**
 * The thumbs shown on each card: a guest's from this browser, a signed-in user's from the server.
 * `changeFeedback` saves a vote and then calls `onVoted`, since a vote reorders what the feed shows
 * next. It throws on failure (except an expired session) so the card can show the message.
 */
export function useVideoFeedback(user: User | null, onLogout: () => void, onVoted: () => void) {
  const [feedbackByVideo, setFeedbackByVideo] = useState<Record<string, VideoFeedback>>({});
  const [error, setError] = useState<string | null>(null);
  // Votes made while the load below was out. They win over what it returns.
  const changes = useRef<Record<string, VideoFeedback | null>>({});

  useEffect(() => {
    if (!user) {
      // A guest's thumbs live in this browser (lib/guestVotes.ts).
      setFeedbackByVideo(guestVotesById(loadGuestVotes()));
      changes.current = {};
      return;
    }
    // Signing in drops the browser's guest votes. They aren't copied to the account: on a shared
    // computer they may be someone else's, and they'd otherwise carry over to the next guest.
    clearGuestVotes();

    let cancelled = false;
    fetchMyVideoFeedback()
      .then((saved) => {
        if (cancelled) return;
        const feedback: Record<string, VideoFeedback> = {};
        saved.likedVideos.forEach((video) => {
          feedback[video.youtubeId] = 'liked';
        });
        saved.dislikedVideos.forEach((video) => {
          feedback[video.youtubeId] = 'disliked';
        });
        Object.entries(changes.current).forEach(([youtubeId, choice]) => {
          if (choice === null) delete feedback[youtubeId];
          else feedback[youtubeId] = choice;
        });
        setFeedbackByVideo(feedback);
        setError(null);
      })
      .catch((err: unknown) => {
        if (cancelled) return;
        if (isSessionExpired(err)) onLogout();
        else setError(err instanceof Error ? err.message : 'Could not load saved video feedback.');
      });
    return () => {
      cancelled = true;
    };
  }, [user]);

  // Stable, since it's passed to every VideoCard. The card that was disliked stays where it is,
  // so the choice can be undone.
  const changeFeedback = useStableCallback(async (youtubeId: string, feedback: VideoFeedback | null) => {
    if (!user) {
      setFeedbackByVideo(guestVotesById(saveGuestVote(youtubeId, feedback)));
      onVoted();
      return;
    }
    try {
      await saveMyVideoFeedback(youtubeId, feedback);
      onVoted();
      changes.current[youtubeId] = feedback;
      setFeedbackByVideo((current) => {
        const next = { ...current };
        if (feedback === null) delete next[youtubeId];
        else next[youtubeId] = feedback;
        return next;
      });
    } catch (err) {
      if (isSessionExpired(err)) {
        onLogout();
        return;
      }
      throw err;
    }
  });

  return { feedbackByVideo, error, changeFeedback };
}
