import { lazy, Suspense, useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { ChevronDown, ChevronUp, CircleAlert, Inbox, Keyboard, Loader2 } from 'lucide-react';
import type { User } from '../api/auth';
import type { SavedVideo, Topic, VideoLength } from '../api/feed';
import { addToPlaylist, createPlaylist, deletePlaylist, removeFromPlaylist } from '../api/playlists';
import FeedHeader from '../components/FeedHeader';
import FeedLengthFilter from '../components/FeedLengthFilter';
import FeedSidebar from '../components/FeedSidebar';
import UpNext from '../components/UpNext';
import VideoCard, { videoCardId } from '../components/VideoCard';
import ReadingCard from '../components/ReadingCard';
import FlashcardFeedCard, { flashcardCardId } from '../components/FlashcardFeedCard';
import ReviewFeedCard, { reviewCardId } from '../components/ReviewFeedCard';
import CheckpointFeedCard, { checkpointCardId } from '../components/CheckpointFeedCard';
import QuickCheckFeedCard from '../components/QuickCheckFeedCard';
import ShortcutsDialog from '../components/ShortcutsDialog';
import { Alert } from '@/components/ui/alert';
import { Button } from '@/components/ui/button';
import { countWatchedToday, formatCapped } from '@/lib/activity';
import { loadFeedLength, saveFeedLength } from '@/lib/feedLength';
import { useStableCallback } from '@/lib/useStableCallback';
import PageLoading from '../components/PageLoading';
import { CARDS_PER_GROUP, groupFlashcards, insertCheckpoints, interleaveFeed, itemIndexOfVideo, sameItem, VIDEOS_PER_READING, videoIndexAt } from '@/lib/feedItems';
import { runOnCard, shortcutFor } from '@/lib/feedShortcuts';
import { scrollBehavior } from '@/lib/motion';
import { insertReviewCards } from '@/lib/reviewCards';
import { insertQuickChecks, quickCheckCardId } from '@/lib/quickCheckCards';
import { useFeedPages } from '@/hooks/useFeedPages';
import { usePlaylists } from '@/hooks/usePlaylists';
import { useFeedFlashcards } from '@/hooks/useFeedFlashcards';
import { useFeedReview } from '@/hooks/useFeedReview';
import { useReadings } from '@/hooks/useReadings';
import { useReadyCheckpoints } from '@/hooks/useReadyCheckpoints';
import { useFeedQuickChecks } from '@/hooks/useFeedQuickChecks';
import { useSavedVideos } from '@/hooks/useSavedVideos';
import { useTopics } from '@/hooks/useTopics';
import { useVideoFeedback } from '@/hooks/useVideoFeedback';
import { useWatchTimes } from '@/hooks/useWatchTimes';

// Pages opened from the Profile menu are loaded the first time they're opened, so the feed shows
// up without first downloading the admin tools, leaderboard and so on.
const AdminPage = lazy(() => import('./AdminPage'));
const LeaderboardPage = lazy(() => import('./LeaderboardPage'));
const YourVideosPage = lazy(() => import('./YourVideosPage'));
const WatchHistoryPage = lazy(() => import('./WatchHistoryPage'));
const AccountPage = lazy(() => import('./AccountPage'));

// How long a video opened from "Your videos" stays outlined.
const HIGHLIGHT_MS = 3000;
// The feed's seed is picked from 0 up to (not including) this.
const SEED_RANGE = 1_000_000_000;
// A Quick read too long for the screen is scrolled by this share of its height per key press, so
// a line or two from before stays in view.
const READING_SCROLL_STEP = 0.8;
// How long a keyboard shortcut's note ("Liked.", "Log in to save videos.") stays on screen.
const SHORTCUT_NOTE_MS = 4000;

interface Props {
  topicIds: number[];
  user: User | null;
  onEditInterests: () => void;
  /** Adds one topic to the user's interests, from "Explore more subjects". Throws on failure. */
  onAddTopic?: (topicId: number) => Promise<void>;
  onLogout: () => void;
  /** The account was just deleted: back to the login page, without calling logout. */
  onAccountDeleted?: () => void;
  /** The username was changed on the Account page. */
  onUserUpdated?: (user: User) => void;
}

// How many subjects "Explore more subjects" suggests.
const SUGGESTIONS = 4;

/**
 * Subjects the feed isn't built from yet, to suggest adding. Starts at a spot picked by the feed's
 * seed so each visit suggests different ones, but they don't jump around while scrolling.
 */
export function suggestSubjects(topics: Topic[], topicIds: number[], seed: number, count = SUGGESTIONS) {
  const picked = new Set(topicIds);
  const subjects = topics.filter((topic) => topic.parentId === null && !picked.has(topic.id));
  if (subjects.length <= count) return subjects;
  const start = seed % subjects.length;
  return [...subjects.slice(start), ...subjects.slice(0, start)].slice(0, count);
}

// The scrolling video feed. Loading data lives in the hooks under src/hooks; this page puts it
// together, handles scrolling and switches between the feed and the Profile menu pages.
// App.tsx remounts this page when the interests change, which starts a fresh feed.
export default function FeedPage({ topicIds, user, onEditInterests, onAddTopic, onLogout, onAccountDeleted, onUserUpdated }: Props) {
  // A random seed per visit gives a new shuffle each time, but stays fixed while scrolling so
  // pages don't repeat videos.
  const [seed] = useState(() => Math.floor(Math.random() * SEED_RANGE));
  // A video opened from "Your videos": outlined for a moment, and scrolled to once.
  const [openedVideoId, setOpenedVideoId] = useState<string | null>(null);
  const scrollToOpened = useRef(false);
  // Which video fills the feed right now, for the "Up next" column.
  const [currentIndex, setCurrentIndex] = useState(0);
  // Which screen is showing. FeedPage stays mounted, so the loaded videos are still there on the way back.
  const [view, setView] = useState<'feed' | 'liked' | 'history' | 'leaderboard' | 'admin' | 'account'>('feed');
  // Set when Your videos was opened from a "Study notebook" link, so it scrolls to the notebook.
  const [focusNotebook, setFocusNotebook] = useState(false);
  // Set when Your videos was opened from a "Flashcards" link, so it opens on that tab.
  const [focusFlashcards, setFocusFlashcards] = useState(false);
  // Set when Your videos was opened from a "Mastery" link, so it opens on that tab.
  const [focusMastery, setFocusMastery] = useState(false);
  const listRef = useRef<HTMLDivElement>(null);
  const sentinelRef = useRef<HTMLDivElement>(null);
  // The "?" list of keyboard shortcuts, and the short note a shortcut leaves (read out politely).
  const [shortcutsOpen, setShortcutsOpen] = useState(false);
  const [shortcutNote, setShortcutNote] = useState<string | null>(null);

  const topics = useTopics();
  const readings = useReadings(topicIds, seed);
  const { watchTimes, historyLimit, recordPlay, syncWatchTimes } = useWatchTimes(user);
  const { savedIds, toggleSaved, removeNotebookVideo } = useSavedVideos(user, onLogout);
  const { playlists, error: playlistsError, retry: retryPlaylists, change: changePlaylists } = usePlaylists(user, onLogout);
  // Any / Shorts / Long, remembered in this browser. A new choice starts the feed again.
  const [length, setLength] = useState(loadFeedLength);
  const { videos, nextPage, loading, error, finding, restartPaging, retry, addToTop } = useFeedPages({
    topicIds,
    seed,
    user,
    sentinelRef,
    listRef,
    visible: view === 'feed',
    length,
  });
  function changeLength(next: VideoLength) {
    saveFeedLength(next);
    setLength(next);
    if (listRef.current) listRef.current.scrollTop = 0;
    setCurrentIndex(0);
  }
  // A vote reorders what comes next, so paging starts again after one.
  const { feedbackByVideo, error: feedbackError, changeFeedback } = useVideoFeedback(user, onLogout, restartPaging);

  // One Flashcards card per VIDEOS_PER_READING videos loaded, so enough cards are asked for to fill them.
  const flashcards = useFeedFlashcards(topicIds, seed,
    Math.ceil(videos.length / VIDEOS_PER_READING) * CARDS_PER_GROUP, user?.id ?? null);
  const flashcardGroups = useMemo(() => groupFlashcards(flashcards.cards), [flashcards.cards]);
  // Missed quiz questions due for review, one Review card per 10 videos (signed in only).
  const reviewSlots = useFeedReview(user?.id ?? null, videos.length);
  // Signed-in users with a topic checkpoint unlocked get a "Checkpoint ready" card now and then.
  const readyCheckpoints = useReadyCheckpoints(user?.id ?? null);
  // AI-written practice questions from Quick reads, one after the 7th video of every 10 (guests too).
  const quickChecks = useFeedQuickChecks(topicIds, seed, user?.id ?? null);
  // The helpers count videos, not items, so their order doesn't move any kind of card.
  const items = useMemo(
    () => insertQuickChecks(insertCheckpoints(
      insertReviewCards(interleaveFeed(videos, readings, flashcardGroups), reviewSlots), readyCheckpoints), quickChecks),
    [videos, readings, flashcardGroups, reviewSlots, readyCheckpoints, quickChecks],
  );
  // Readings and flashcards load on their own, so they can arrive after someone has scrolled past them, and a
  // video saved from "Your videos" can be added at the top. Either moves the cards below it down
  // one; keep the card that was on screen in view instead of letting the feed jump.
  const shownItems = useRef(items);
  useLayoutEffect(() => {
    const before = shownItems.current;
    shownItems.current = items;
    const list = listRef.current;
    const onScreen = before[currentIndex];
    if (before === items || !list || list.clientHeight === 0 || !onScreen) return;
    const now = items.findIndex((item) => sameItem(item, onScreen));
    if (now >= 0 && now !== currentIndex) {
      list.scrollTop = now * list.clientHeight;
      setCurrentIndex(now);
    }
  }, [items]);

  // The handlers passed to every VideoCard are wrapped in useStableCallback, so the memoized cards
  // skip re-rendering when only the feed's scroll position or other state changes.
  const togglePlaylistSaved = useStableCallback((youtubeId: string, playlistId: number, save: boolean) =>
    changePlaylists(() => (save ? addToPlaylist(playlistId, youtubeId) : removeFromPlaylist(playlistId, youtubeId))));

  const createPlaylistAndSave = useStableCallback((youtubeId: string, name: string) =>
    changePlaylists(async () => {
      const playlist = await createPlaylist(name);
      await addToPlaylist(playlist.id, youtubeId);
    }));

  // Each video is exactly as tall as the list, so the scroll position says which one is showing.
  function handleFeedScroll() {
    const list = listRef.current;
    if (list && list.clientHeight > 0) setCurrentIndex(Math.round(list.scrollTop / list.clientHeight));
  }

  // index counts videos only (it comes from Up next), but Quick reads take up cards too.
  function scrollToVideo(index: number) {
    const list = listRef.current;
    const card = itemIndexOfVideo(items, index);
    if (list && card >= 0) list.scrollTo({ top: card * list.clientHeight, behavior: scrollBehavior() });
  }

  // The card filling the feed right now. Each card is as tall as the list, so the scroll position
  // says which one it is.
  function cardInView(): Element | undefined {
    const list = listRef.current;
    if (!list || list.clientHeight <= 0) return undefined;
    return list.querySelectorAll(':scope > .video-card')[Math.round(list.scrollTop / list.clientHeight)];
  }

  // Each card is as tall as the list, so scrolling by the list's height moves exactly one card.
  // A Quick read whose text doesn't fit on a short screen, or a video's summary and quiz that
  // don't fit under it, is scrolled through first, or keyboard users could never reach the end.
  function scrollFeed(direction: -1 | 1) {
    const list = listRef.current;
    if (!list) return;
    const card = cardInView();
    const text = card?.querySelector<HTMLElement>('.reading-scroll, .video-panel-scroll');
    if (text) {
      const room = direction > 0 ? text.scrollHeight - text.clientHeight - text.scrollTop : text.scrollTop;
      if (room > 1) {
        text.scrollBy({ top: direction * Math.min(room, text.clientHeight * READING_SCROLL_STEP), behavior: scrollBehavior() });
        return;
      }
    }
    list.scrollBy({ top: direction * list.clientHeight, behavior: scrollBehavior() });
  }

  // Keyboard shortcuts while the feed is showing (lib/feedShortcuts.ts, and "?" lists them): ↓ or
  // J next card, ↑ or K previous, and L, D, S and Q on the video in view. Ignored while typing,
  // with a modifier key held, or while a dialog or menu is open (the "?" list included).
  const handleShortcut = useStableCallback((event: KeyboardEvent) => {
    const shortcut = shortcutFor(event);
    if (!shortcut) return;
    event.preventDefault();
    if (shortcut === 'next' || shortcut === 'previous') {
      scrollFeed(shortcut === 'next' ? 1 : -1);
    } else if (shortcut === 'help') {
      setShortcutsOpen(true);
    } else {
      setShortcutNote(runOnCard(shortcut, cardInView(), user !== null));
    }
  });
  useEffect(() => {
    if (view !== 'feed') return;
    window.addEventListener('keydown', handleShortcut);
    return () => window.removeEventListener('keydown', handleShortcut);
  }, [view]);

  // A shortcut's note goes away after a few seconds.
  useEffect(() => {
    if (!shortcutNote) return;
    const timer = setTimeout(() => setShortcutNote(null), SHORTCUT_NOTE_MS);
    return () => clearTimeout(timer);
  }, [shortcutNote]);

  // Shows a video picked on "Your videos" in the feed. If it isn't in the pages loaded so far, it's
  // added at the top.
  function openSavedVideo(saved: SavedVideo) {
    addToTop({ youtubeId: saved.youtubeId, title: saved.title, channelTitle: saved.creator });
    scrollToOpened.current = true;
    setOpenedVideoId(saved.youtubeId);
    setView('feed');
  }

  // Once the feed is back on screen, scroll to the opened video (only once, so coming back to the
  // feed later doesn't jump there again).
  useEffect(() => {
    if (view !== 'feed' || !openedVideoId || !scrollToOpened.current) return;
    scrollToOpened.current = false;
    // getElementById, not querySelector: the id is never parsed as a CSS selector.
    document.getElementById(videoCardId(openedVideoId))?.scrollIntoView({ block: 'start' });
  }, [view, openedVideoId]);

  // The outline on the opened video fades after a few seconds.
  useEffect(() => {
    if (!openedVideoId) return;
    const timer = setTimeout(() => setOpenedVideoId(null), HIGHLIGHT_MS);
    return () => clearTimeout(timer);
  }, [openedVideoId]);

  // Stable, since it's passed to every Review card.
  const openReviewVideo = useStableCallback(openSavedVideo);

  // Stable, since it's passed to every VideoCard (for the quiz's "See the leaderboard").
  const showLeaderboard = useStableCallback(() => setView('leaderboard'));

  // The BrainFeed logo: back to the first video when already on the feed.
  function scrollToTop() {
    listRef.current?.scrollTo({ top: 0, behavior: scrollBehavior() });
  }

  // Memoized because FeedPage re-renders whenever the video on screen changes while scrolling.
  const topicName = useMemo(() => new Map((topics ?? []).map((topic) => [topic.id, topic.name])), [topics]);
  const pickedTopicNames = useMemo(
    () => (topics === null ? null : topicIds.flatMap((id) => topicName.get(id) ?? [])),
    [topics, topicIds, topicName],
  );
  const suggestions = useMemo(() => suggestSubjects(topics ?? [], topicIds, seed), [topics, topicIds, seed]);

  // A video in the notebook and a playlist counts once, same as the Saved tab on "Your videos".
  const savedCount = useMemo(
    () => new Set([...savedIds, ...(playlists ?? []).flatMap((playlist) => playlist.videos.map((video) => video.youtubeId))]).size,
    [savedIds, playlists],
  );
  const likedCount = useMemo(() => Object.values(feedbackByVideo).filter((choice) => choice === 'liked').length, [feedbackByVideo]);
  const activity = user
    ? {
        watchedToday: watchTimes ? formatCapped(countWatchedToday(watchTimes), historyLimit) : '–',
        saved: savedCount,
        liked: likedCount,
      }
    : undefined;

  const isEmpty = videos.length === 0 && nextPage === null && !loading && !error && !finding;

  const navigation = {
    user,
    onBack: () => setView('feed'),
    onEditInterests,
    onShowLikedVideos: () => { setFocusNotebook(false); setFocusFlashcards(false); setFocusMastery(false); setView('liked'); },
    onShowNotebook: () => { setFocusNotebook(true); setFocusFlashcards(false); setFocusMastery(false); setView('liked'); },
    onShowFlashcards: user ? () => { setFocusNotebook(false); setFocusFlashcards(true); setFocusMastery(false); setView('liked'); } : undefined,
    onShowMastery: user ? () => { setFocusNotebook(false); setFocusFlashcards(false); setFocusMastery(true); setView('liked'); } : undefined,
    onShowLeaderboard: showLeaderboard,
    onShowHistory: () => setView('history'),
    onShowAdmin: () => setView('admin'),
    onShowAccount: () => setView('account'),
    onLogout,
  };

  if (view === 'liked') {
    return (
      <Suspense fallback={<PageLoading />}>
        <YourVideosPage
          {...navigation}
          focusNotebook={focusNotebook}
          focusFlashcards={focusFlashcards}
          focusMastery={focusMastery}
          onOpenVideo={openSavedVideo}
          onRemoveNotebookVideo={removeNotebookVideo}
          playlists={playlists}
          playlistsError={playlistsError}
          onRetryPlaylists={retryPlaylists}
          onCreatePlaylist={(name) => changePlaylists(() => createPlaylist(name))}
          onDeletePlaylist={(playlistId) => changePlaylists(() => deletePlaylist(playlistId))}
          onRemoveFromPlaylist={(playlistId, youtubeId) => changePlaylists(() => removeFromPlaylist(playlistId, youtubeId))}
        />
      </Suspense>
    );
  }
  if (view === 'history') return <Suspense fallback={<PageLoading />}><WatchHistoryPage {...navigation} onOpenVideo={openSavedVideo} onHistoryChanged={syncWatchTimes} /></Suspense>;
  if (view === 'leaderboard') return <Suspense fallback={<PageLoading />}><LeaderboardPage {...navigation} /></Suspense>;
  if (view === 'admin') return <Suspense fallback={<PageLoading />}><AdminPage {...navigation} /></Suspense>;
  if (view === 'account') {
    return <Suspense fallback={<PageLoading />}><AccountPage {...navigation} onAccountDeleted={onAccountDeleted ?? onLogout} onUserUpdated={onUserUpdated} /></Suspense>;
  }

  return (
    <div id="feed-page" className="feed-page flex h-dvh flex-col">
      <FeedHeader
        user={user}
        onGoHome={scrollToTop}
        onEditInterests={onEditInterests}
        onShowLikedVideos={navigation.onShowLikedVideos}
        onShowNotebook={navigation.onShowNotebook}
        onShowFlashcards={navigation.onShowFlashcards}
        onShowMastery={navigation.onShowMastery}
        onShowLeaderboard={navigation.onShowLeaderboard}
        onShowHistory={navigation.onShowHistory}
        onShowAdmin={navigation.onShowAdmin}
        onShowAccount={navigation.onShowAccount}
        onLogout={onLogout}
      />

      <div className="flex min-h-0 flex-1">
        <FeedSidebar
          user={user}
          topicNames={pickedTopicNames}
          onGoHome={scrollToTop}
          onEditInterests={onEditInterests}
          onShowLikedVideos={navigation.onShowLikedVideos}
          onShowNotebook={navigation.onShowNotebook}
          onShowFlashcards={navigation.onShowFlashcards}
          onShowMastery={navigation.onShowMastery}
          onShowHistory={navigation.onShowHistory}
          onShowLeaderboard={navigation.onShowLeaderboard}
          onShowAdmin={navigation.onShowAdmin}
          onShowAccount={navigation.onShowAccount}
          onLogin={onLogout}
          activity={activity}
        />

        <main className="relative flex min-w-0 flex-1 flex-col">
          {/* A slim bar of its own rather than over the video, so it never covers the player. */}
          <div className="feed-toolbar flex shrink-0 justify-end border-b px-4 py-1.5 sm:px-6">
            <FeedLengthFilter value={length} onChange={changeLength} />
          </div>
          <nav
            // Hidden on phones, where people swipe instead and the buttons would cover the video.
            className="feed-scroll-controls absolute top-1/2 right-4 z-10 hidden -translate-y-1/2 flex-col gap-2 sm:flex"
            aria-label="Feed navigation"
          >
            <Button variant="outline" size="icon" className="rounded-full bg-card/80 shadow-md backdrop-blur" aria-label="Scroll up" title="Previous video (↑ or K)" onClick={() => scrollFeed(-1)}>
              <ChevronUp aria-hidden="true" />
            </Button>
            <Button variant="outline" size="icon" className="rounded-full bg-card/80 shadow-md backdrop-blur" aria-label="Scroll down" title="Next video (↓ or J)" onClick={() => scrollFeed(1)}>
              <ChevronDown aria-hidden="true" />
            </Button>
            <Button
              variant="ghost"
              size="icon"
              className="feed-shortcuts-hint mt-2 rounded-full text-muted-foreground"
              aria-label="Keyboard shortcuts (?)"
              title="Keyboard shortcuts (?)"
              onClick={() => setShortcutsOpen(true)}
            >
              <Keyboard aria-hidden="true" />
            </Button>
          </nav>
          <ShortcutsDialog open={shortcutsOpen} onClose={() => setShortcutsOpen(false)} />
          {/* Always in the page, so screen readers hear each new note. */}
          <p aria-live="polite" aria-atomic="true" className="pointer-events-none absolute bottom-4 left-1/2 z-10 -translate-x-1/2">
            {shortcutNote && (
              <span className="feed-shortcut-note block rounded-full border bg-popover px-4 py-2 text-sm text-popover-foreground shadow-lg">
                {shortcutNote}
              </span>
            )}
          </p>

          <div ref={listRef} id="feed-list" className="feed-list min-h-0 flex-1 overflow-y-auto" onScroll={handleFeedScroll}>
            {feedbackError && (
              <div className="mx-auto max-w-3xl px-4 pt-4 sm:px-6">
                <Alert variant="destructive" role="alert">
                  <CircleAlert aria-hidden="true" />
                  {feedbackError}
                </Alert>
              </div>
            )}
            {items.map((item) => {
              if (item.kind === 'reading') {
                return <ReadingCard key={`reading-${item.reading.id}`} reading={item.reading} />;
              }
              if (item.kind === 'flashcards') {
                return <FlashcardFeedCard key={flashcardCardId(item.cards)} cards={item.cards} signedIn={flashcards.signedIn} />;
              }
              if (item.kind === 'review') {
                return <ReviewFeedCard key={reviewCardId(item.question)} question={item.question} onOpenVideo={openReviewVideo} />;
              }
              if (item.kind === 'checkpoint') {
                return <CheckpointFeedCard key={checkpointCardId(item.topic)} topic={item.topic} />;
              }
              if (item.kind === 'quickCheck') {
                return <QuickCheckFeedCard key={quickCheckCardId(item.check)} check={item.check} />;
              }
              const video = item.video;
              return (
                <VideoCard
                  key={video.youtubeId}
                  video={video}
                  topicName={video.topicId !== undefined ? topicName.get(video.topicId) : undefined}
                  canSave={user !== null}
                  saved={savedIds.has(video.youtubeId)}
                  onToggleSaved={toggleSaved}
                  feedback={feedbackByVideo[video.youtubeId] ?? null}
                  onFeedbackChange={changeFeedback}
                  highlighted={video.youtubeId === openedVideoId}
                  onPlay={recordPlay}
                  playlists={playlists ?? undefined}
                  onTogglePlaylist={togglePlaylistSaved}
                  onCreatePlaylist={createPlaylistAndSave}
                  onShowLeaderboard={navigation.onShowLeaderboard}
                />
              );
            })}

            {isEmpty && (
              <FeedMessage icon={<Inbox />}>
                <p className="font-medium">No videos for these topics yet.</p>
                <p className="text-sm text-muted-foreground">New videos are fetched from YouTube regularly. Try more topics, or check back later.</p>
              </FeedMessage>
            )}
            {error && (
              <FeedMessage icon={<CircleAlert className="text-destructive" />}>
                <p className="font-medium text-destructive" role="alert">
                  {error}
                </p>
                <Button variant="outline" className="mt-2" onClick={retry}>
                  Try again
                </Button>
              </FeedMessage>
            )}
            {finding && (
              <FeedMessage icon={<Loader2 className="animate-spin text-primary" />} role="status">
                <p className="font-medium">Finding videos for these topics…</p>
                <p className="text-sm text-muted-foreground">This usually takes a few seconds.</p>
              </FeedMessage>
            )}
            {loading && !finding && (
              <p className="feed-message flex items-center justify-center gap-2 py-8 text-sm text-muted-foreground">
                <Loader2 aria-hidden="true" className="size-4 animate-spin" />
                Loading…
              </p>
            )}

            <div ref={sentinelRef} className="feed-sentinel h-px" />
          </div>
        </main>

        <UpNext
          videos={videos}
          currentIndex={videoIndexAt(items, currentIndex)}
          loading={loading || finding}
          onSelect={scrollToVideo}
          suggestions={suggestions}
          onAddTopic={onAddTopic}
        />
      </div>
    </div>
  );
}

// A centered message in the middle of the feed (empty, error, or still searching YouTube).
function FeedMessage({ icon, role, children }: { icon: ReactNode; role?: string; children: ReactNode }) {
  return (
    <div
      className="feed-message mx-auto flex max-w-md animate-fade-in-up flex-col items-center gap-2 px-6 py-16 text-center"
      role={role}
    >
      <span aria-hidden="true" className="mb-2 flex size-14 items-center justify-center rounded-full border bg-card shadow-sm [&_svg]:size-6">
        {icon}
      </span>
      {children}
    </div>
  );
}
