import { useEffect, useRef, useState, type RefObject } from 'react';
import type { User } from '../api/auth';
import { fetchFeed, type FeedVideo, type VideoLength } from '../api/feed';
import { loadGuestVotes } from '@/lib/guestVotes';

// How long to keep checking for videos for brand-new topics: every 3 seconds, for up to a minute.
export const FINDING_CHECK_MS = 3000;
export const MAX_FINDING_CHECKS = 20;
// Start loading the next page once the marker under the last video is this close to the screen,
// so the next videos are usually there before anyone reaches the end.
const LOAD_AHEAD_PX = 600;

/** What the feed hook needs from FeedPage. */
interface Options {
  topicIds: number[];
  /** Fixed while scrolling, so pages don't repeat videos. */
  seed: number;
  user: User | null;
  /** The invisible marker under the last card, and the scrolling list it sits in. */
  sentinelRef: RefObject<HTMLDivElement | null>;
  listRef: RefObject<HTMLDivElement | null>;
  /** False while another screen is showing; the marker is redrawn when the feed comes back. */
  visible: boolean;
  /** The length filter. Changing it starts the feed again from the top. */
  length?: VideoLength;
}

/**
 * The feed's pages: loads one page at a time as the user nears the bottom, keeps checking while
 * the backend is still finding videos for new topics, and starts the order again after a vote.
 */
export function useFeedPages({ topicIds, seed, user, sentinelRef, listRef, visible, length = 'any' }: Options) {
  const [videos, setVideos] = useState<FeedVideo[]>([]);
  const [nextPage, setNextPage] = useState<number | null>(0);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // True while the backend is still finding videos for topics nobody has picked before.
  const [finding, setFinding] = useState(false);

  // A ref, not state, so two quick triggers can't both start loading the same page.
  const loadingRef = useRef(false);
  // The observer can fire once more with an old page number before React replaces it, so check
  // against this to never load the same page twice (which would show duplicate videos).
  const nextPageRef = useRef<number | null>(0);
  // Set the moment a page fails, before React re-renders. The scroll marker's observer is only
  // removed after the error shows, so a scroll in between would otherwise ask again straight away
  // (and hit the rate limit again). Only "Try again" clears it.
  const failedRef = useRef(false);
  // Goes up with every thumbs vote. A vote reorders the feed (disliked videos leave, their channel
  // moves down), so the pages after it start again from page 0 with the same seed. Videos already
  // shown are skipped, and nothing that moved up past the loaded pages is missed.
  const votesVersion = useRef(0);
  // The asOf the backend gave the first page (signed in only). Sent with every later page, so
  // quizzes answered while scrolling don't move the mastery boosts in the pages still to come.
  const asOf = useRef<number | null>(null);
  const findingChecks = useRef(0);
  const findingTimer = useRef<ReturnType<typeof setTimeout>>(undefined);
  // Goes up when the length filter changes, which starts a different feed. A page still loading
  // for the old filter is then thrown away when it arrives. `restarts` redraws the scroll marker's
  // observer, so the first page of the new feed loads even if the list was already at its end.
  const lengthRef = useRef(length);
  const generation = useRef(0);
  const [restarts, setRestarts] = useState(0);

  // Don't keep checking after the user leaves the feed. The flag also covers a check whose answer
  // was still on its way, which would otherwise start a new timer after this cleanup ran.
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
      clearTimeout(findingTimer.current);
    };
  }, []);

  // Loads one page of the feed and adds its videos. Only one load runs at a time, and only for the
  // page that's next (see loadingRef and nextPageRef). When brand-new topics have no videos yet,
  // it checks again every few seconds while the backend searches YouTube.
  async function loadPage(page: number) {
    if (loadingRef.current || page !== nextPageRef.current) return;
    // The scroll marker can ask for page 0 while a "still finding" re-check is waiting. Cancel that
    // one so there's only ever one chain of checks.
    clearTimeout(findingTimer.current);
    loadingRef.current = true;
    failedRef.current = false;
    setLoading(true);
    setError(null);
    const version = votesVersion.current;
    const started = generation.current;
    try {
      // Read fresh each time, so a vote made a moment ago already counts for the next page.
      const result = await (user
        ? fetchFeed(topicIds, seed, page, undefined, asOf.current, lengthRef.current)
        : fetchFeed(topicIds, seed, page, loadGuestVotes(), null, lengthRef.current));
      if (!mounted.current || started !== generation.current) return;
      if (page === 0 && result.videos.length === 0 && result.fetching && findingChecks.current < MAX_FINDING_CHECKS) {
        // Nothing yet, but YouTube is being searched right now. Ask again in a few seconds.
        findingChecks.current++;
        setFinding(true);
        findingTimer.current = setTimeout(() => void loadPage(0), FINDING_CHECK_MS);
        return;
      }
      setFinding(false);
      // The backend swaps in a fresh one once a day has passed, so always keep the latest.
      asOf.current = result.asOf ?? null;
      // A vote while this page was loading: keep its videos, but start the order again after it.
      const next = version === votesVersion.current ? result.nextPage : 0;
      nextPageRef.current = next;
      // New videos can be added while someone scrolls, which shifts the order, so skip repeats.
      setVideos((current) => {
        const shown = new Set(current.map((video) => video.youtubeId));
        return [...current, ...result.videos.filter((video) => !shown.has(video.youtubeId))];
      });
      setNextPage(next);
    } catch (err) {
      if (started !== generation.current) return;
      failedRef.current = true;
      setFinding(false);
      setError(err instanceof Error ? err.message : 'Could not load videos.');
    } finally {
      loadingRef.current = false;
      setLoading(false);
      // The filter changed while this page loaded: let the new feed's first page start now.
      if (started !== generation.current) setRestarts((n) => n + 1);
    }
  }

  // A new length filter is a different feed: start again from page 0 with a fresh asOf.
  useEffect(() => {
    if (lengthRef.current === length) return;
    lengthRef.current = length;
    generation.current++;
    clearTimeout(findingTimer.current);
    findingChecks.current = 0;
    failedRef.current = false;
    asOf.current = null;
    nextPageRef.current = 0;
    setVideos([]);
    setError(null);
    setFinding(false);
    setNextPage(0);
    setRestarts((n) => n + 1);
  }, [length]);

  // See votesVersion. If a page is loading right now, it restarts the order itself when it's done.
  function restartPaging() {
    votesVersion.current++;
    if (!loadingRef.current) {
      nextPageRef.current = 0;
      setNextPage(0);
    }
  }

  // "Try again" after a failed page.
  function retry() {
    if (nextPage !== null) void loadPage(nextPage);
  }

  // Puts a video at the top unless it's already loaded; loadPage skips videos already shown, so it
  // never appears twice.
  function addToTop(video: FeedVideo) {
    setVideos((current) => (current.some((v) => v.youtubeId === video.youtubeId) ? current : [video, ...current]));
  }

  // Load the next page when the invisible marker under the last video comes near the screen.
  useEffect(() => {
    const sentinel = sentinelRef.current;
    if (!sentinel || nextPage === null || error) return;
    const observer = new IntersectionObserver(
      ([entry]) => {
        // The refs, not this render's values: the observer can fire after a page has loaded but
        // before React swaps in the next observer, and the old page number would then be refused.
        const page = nextPageRef.current;
        if (entry.isIntersecting && page !== null && !failedRef.current) void loadPage(page);
      },
      { root: listRef.current, rootMargin: `0px 0px ${LOAD_AHEAD_PX}px 0px` },
    );
    observer.observe(sentinel);
    return () => observer.disconnect();
    // loadPage is left out: it only reads refs and values that can't change while this page is
    // mounted (new topics or a new user remount it). visible is listed because leaving the feed
    // removes the marker and coming back draws a new one to watch, and restarts because a new
    // length filter has to load page 0 even when nextPage was 0 already.
  }, [nextPage, error, visible, restarts]);

  return { videos, nextPage, loading, error, finding, restartPaging, retry, addToTop };
}
