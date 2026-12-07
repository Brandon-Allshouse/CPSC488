import { useEffect, useRef, useState, type FormEvent, type KeyboardEvent, type ReactNode } from 'react';
import { BookOpen, Bookmark, CircleAlert, Heart, History, ListVideo, Loader2, Plus, ThumbsDown, ThumbsUp, Trash2, X } from 'lucide-react';
import { isSessionExpired } from '../api/client';
import { fetchMyVideoFeedback, type MyVideoFeedback, type SavedVideo } from '../api/feed';
import type { Playlist } from '../api/playlists';
import { fetchSavedVideos } from '../api/savedVideos';
import StatTile from '../components/StatTile';
import StudyNotebook from '../components/StudyNotebook';
import LearningProgressPanel from '../components/LearningProgressPanel';
import MissedQuestionsPanel from '../components/MissedQuestionsPanel';
import FlashcardStudyPanel from '../components/FlashcardStudyPanel';
import MasteryPanel from '../components/MasteryPanel';
import PageLayout, { type PageNavigation } from '@/components/layout/PageLayout';
import { Alert } from '@/components/ui/alert';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { Card, CardContent, CardHeader } from '@/components/ui/card';
import { Input } from '@/components/ui/input';
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table';
import { scrollBehavior } from '@/lib/motion';
import { cn } from '@/lib/utils';
import { MAX_PLAYLIST_NAME } from '../validation';

// The tabs across the top of the page.
type Tab = 'saved' | 'progress' | 'review' | 'flashcards' | 'mastery' | 'liked' | 'disliked';

interface Props extends PageNavigation {
  /** Opened from a "Study notebook" link: scroll to the notebook once it has loaded. */
  focusNotebook?: boolean;
  /** Opened from a "Flashcards" link: start on the Flashcards tab (signed-in users only). */
  focusFlashcards?: boolean;
  /** Opened from a "Mastery" link: start on the Mastery tab (signed-in users only). */
  focusMastery?: boolean;
  /** Goes back to the feed and shows this video there. */
  onOpenVideo: (video: SavedVideo) => void;
  /** Removes a notebook entry and updates the feed's saved indicator. */
  onRemoveNotebookVideo: (youtubeId: string) => Promise<void>;
  /** The user's playlists, kept by FeedPage so the feed's Save buttons stay in step. null while loading. */
  playlists: Playlist[] | null;
  /** Set if the playlists couldn't be loaded, so the Saved tab shows it instead of loading forever. */
  playlistsError?: string | null;
  /** Loads the playlists again after playlistsError. */
  onRetryPlaylists?: () => void;
  onCreatePlaylist: (name: string) => Promise<void>;
  onDeletePlaylist: (playlistId: number) => Promise<void>;
  onRemoveFromPlaylist: (playlistId: number, youtubeId: string) => Promise<void>;
}

// "Your videos": the study notebook, saved playlists, and liked and disliked videos. All saved on the server, so
// signed-in users only. Watch history has its own page (WatchHistoryPage), linked from here.
export default function YourVideosPage({
  onOpenVideo,
  onRemoveNotebookVideo,
  playlists,
  playlistsError = null,
  onRetryPlaylists,
  onCreatePlaylist,
  onDeletePlaylist,
  onRemoveFromPlaylist,
  focusNotebook = false,
  focusFlashcards = false,
  focusMastery = false,
  ...navigation
}: Props) {
  const { user, onLogout } = navigation;
  const [tab, setTab] = useState<Tab>(!user ? 'saved' : focusFlashcards ? 'flashcards' : focusMastery ? 'mastery' : 'saved');
  const [feedback, setFeedback] = useState<MyVideoFeedback | null>(null);
  const [loading, setLoading] = useState(user !== null);
  const [error, setError] = useState<string | null>(null);
  const [newName, setNewName] = useState('');
  const [playlistError, setPlaylistError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const playlistPending = useRef(false);
  const [notebookVideos, setNotebookVideos] = useState<SavedVideo[] | null>(null);
  const [notebookLoadError, setNotebookLoadError] = useState<string | null>(null);
  const [notebookActionError, setNotebookActionError] = useState<string | null>(null);
  const [notebookBusy, setNotebookBusy] = useState(false);
  const notebookPending = useRef(false);
  const [notebookDirty, setNotebookDirty] = useState(false);
  // Bumped by the "Try again" buttons after a failed load, which runs that load again.
  const [notebookTries, setNotebookTries] = useState(0);
  const [feedbackTries, setFeedbackTries] = useState(0);

  // Loads the Study notebook's videos. `cancelled` drops a late answer if the page closes first.
  useEffect(() => {
    let cancelled = false;
    setNotebookVideos(null);
    setNotebookLoadError(null);
    setNotebookActionError(null);
    if (!user) return;
    fetchSavedVideos()
      .then((videos) => {
        if (!cancelled) {
          setNotebookVideos(videos.map((video) => ({
            youtubeId: video.youtubeId,
            title: video.title,
            creator: video.channelTitle,
          })));
        }
      })
      .catch((err: unknown) => {
        if (cancelled) return;
        if (isSessionExpired(err)) onLogout();
        else setNotebookLoadError(err instanceof Error ? err.message : 'Could not load your study collection.');
      });
    return () => { cancelled = true; };
  }, [user, notebookTries]);

  // Switches to the Saved tab and scrolls to the Study notebook.
  function scrollToNotebook() {
    setTab('saved');
    // After React shows the Saved tab. Focus moves too, so keyboard and screen reader users land there.
    requestAnimationFrame(() => {
      const heading = document.getElementById('study-notebook-title');
      heading?.scrollIntoView({ block: 'start', behavior: scrollBehavior() });
      heading?.focus({ preventScroll: true });
    });
  }

  // Waits for the notebook to load (or fail), so the scroll lands on the final layout.
  const notebookSettled = !user || notebookVideos !== null || notebookLoadError !== null;
  useEffect(() => {
    if (focusNotebook && notebookSettled) scrollToNotebook();
  }, [focusNotebook, notebookSettled]);

  // Takes a video out of the notebook (through FeedPage, so the feed's bookmark updates too).
  async function removeNotebookEntry(youtubeId: string) {
    if (notebookPending.current) return;
    notebookPending.current = true;
    setNotebookBusy(true);
    setNotebookActionError(null);
    try {
      await onRemoveNotebookVideo(youtubeId);
      setNotebookVideos((current) => current?.filter((video) => video.youtubeId !== youtubeId) ?? []);
    } catch (err) {
      if (isSessionExpired(err)) onLogout();
      else setNotebookActionError(err instanceof Error ? err.message : 'Could not remove this study video.');
    } finally {
      notebookPending.current = false;
      setNotebookBusy(false);
    }
  }

  // Loads the liked and disliked lists. `cancelled` drops a late answer if the page closes first.
  useEffect(() => {
    if (!user) {
      setLoading(false);
      return;
    }

    let cancelled = false;
    setLoading(true);
    setError(null);
    fetchMyVideoFeedback()
      .then((saved) => {
        if (!cancelled) {
          setFeedback(saved);
          setError(null);
        }
      })
      .catch((err: unknown) => {
        if (!cancelled) {
          if (isSessionExpired(err)) {
            onLogout();
          } else {
            setError(err instanceof Error ? err.message : 'Could not load saved videos.');
          }
        }
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [user, feedbackTries]);

  // Runs a playlist change and shows its error (e.g. "name already used") on the Saved tab.
  // One at a time: the ref catches a double click that lands before the buttons re-render disabled.
  async function runPlaylistAction(action: () => Promise<void>) {
    if (playlistPending.current) return;
    playlistPending.current = true;
    setBusy(true);
    setPlaylistError(null);
    try {
      await action();
    } catch (err) {
      setPlaylistError(err instanceof Error ? err.message : 'Something went wrong.');
    } finally {
      playlistPending.current = false;
      setBusy(false);
    }
  }

  // Makes a new, empty playlist from the name box.
  function handleCreate(e: FormEvent) {
    e.preventDefault();
    const name = newName.trim();
    if (!name) return;
    void runPlaylistAction(async () => {
      await onCreatePlaylist(name);
      setNewName('');
    });
  }

  // A table of videos. Titles open the video in the feed; `action` adds a button per row.
  function renderVideos(videos: SavedVideo[], emptyMessage: string, action?: (video: SavedVideo) => ReactNode) {
    return (
      <Table className="your-videos-table">
        <TableHeader>
          <TableRow>
            <TableHead scope="col">Title</TableHead>
            <TableHead scope="col">Creator</TableHead>
            {action && (
              <TableHead scope="col" className="w-12">
                <span className="sr-only">Actions</span>
              </TableHead>
            )}
          </TableRow>
        </TableHeader>
        <TableBody>
          {videos.length === 0 ? (
            <TableRow>
              <TableCell colSpan={action ? 3 : 2} className="py-8 text-center text-muted-foreground">
                {emptyMessage}
              </TableCell>
            </TableRow>
          ) : (
            videos.map((video) => (
              <TableRow key={video.youtubeId}>
                {/* Titles and creators come from YouTube: plain JSX text only. */}
                <TableCell className="font-medium">
                  <button
                    type="button"
                    className="cursor-pointer text-left underline-offset-4 transition-colors duration-150 hover:text-primary hover:underline"
                    title="Watch in your feed"
                    onClick={() => onOpenVideo(video)}
                  >
                    {video.title}
                  </button>
                </TableCell>
                <TableCell className="text-muted-foreground">{video.creator}</TableCell>
                {action && <TableCell className="text-right">{action(video)}</TableCell>}
              </TableRow>
            ))
          )}
        </TableBody>
      </Table>
    );
  }

  // What guests see in place of a list.
  function signInMessage(what: string) {
    return <p className="py-6 text-center text-sm text-muted-foreground">Sign in to see your {what}.</p>;
  }

  // A spinner with a line of text, while a list loads.
  function loadingMessage(text: string) {
    return (
      <p className="flex items-center justify-center gap-2 py-6 text-sm text-muted-foreground">
        <Loader2 aria-hidden="true" className="size-4 animate-spin" />
        {text}
      </p>
    );
  }

  // A red alert with the error's message, and a "Try again" button when a failed load can be retried.
  function errorAlert(message: string, onRetry?: () => void) {
    return (
      <Alert variant="destructive" role="alert">
        <CircleAlert aria-hidden="true" />
        <span>{message}</span>
        {onRetry && (
          <Button variant="outline" size="sm" onClick={onRetry}>
            Try again
          </Button>
        )}
      </Alert>
    );
  }

  // One card on the page: an icon, a heading (focusable, for scrolling to it), a count and a body.
  function section(id: string, title: ReactNode, icon: ReactNode, count: number | undefined, body: ReactNode, actions?: ReactNode) {
    return (
      <Card key={id} className="your-videos-section" aria-labelledby={id} role="region">
        <CardHeader className="flex-row items-center gap-2">
          {icon}
          {/* Playlist names are typed by the user: plain JSX text only. */}
          <h2 id={id} tabIndex={-1} className="truncate text-lg outline-none">
            {title}
          </h2>
          {count !== undefined && <Badge variant="secondary" className="ml-auto">{count}</Badge>}
          {actions}
        </CardHeader>
        <CardContent>{body}</CardContent>
      </Card>
    );
  }

  // The Liked or Disliked tab.
  function feedbackSection(kind: 'liked' | 'disliked') {
    const videos = kind === 'liked' ? feedback?.likedVideos : feedback?.dislikedVideos;
    let body: ReactNode;
    if (!user) body = signInMessage(`${kind} videos`);
    else if (loading) body = loadingMessage('Loading saved videos…');
    else if (error) body = errorAlert(error, () => setFeedbackTries((n) => n + 1));
    else body = renderVideos(videos ?? [], kind === 'liked' ? 'No liked videos yet.' : 'No disliked videos yet.');
    return section(
      `${kind}-videos-title`,
      kind === 'liked' ? 'Liked videos' : 'Disliked videos',
      kind === 'liked' ? (
        <ThumbsUp aria-hidden="true" className="size-5 text-primary" />
      ) : (
        <ThumbsDown aria-hidden="true" className="size-5 text-destructive" />
      ),
      videos?.length,
      body,
    );
  }

  // Runs `action`, but asks first if a study note has unsaved edits.
  function leaveNotebook(action: () => void) {
    if (!notebookDirty || window.confirm('Discard your unsaved note changes?')) action();
  }

  const guardedNavigation = {
    ...navigation,
    onBack: () => leaveNotebook(navigation.onBack),
    onEditInterests: () => leaveNotebook(navigation.onEditInterests),
    onShowLikedVideos: () => leaveNotebook(navigation.onShowLikedVideos),
    // Already on this page, so just jump to the notebook instead of reloading.
    onShowNotebook: navigation.onShowNotebook ? scrollToNotebook : undefined,
    onShowFlashcards: navigation.onShowFlashcards ? () => leaveNotebook(() => setTab('flashcards')) : undefined,
    onShowMastery: navigation.onShowMastery ? () => leaveNotebook(() => setTab('mastery')) : undefined,
    onShowLeaderboard: () => leaveNotebook(navigation.onShowLeaderboard),
    onShowHistory: navigation.onShowHistory ? () => leaveNotebook(navigation.onShowHistory!) : undefined,
    onShowAdmin: navigation.onShowAdmin ? () => leaveNotebook(navigation.onShowAdmin!) : undefined,
    onShowAccount: navigation.onShowAccount ? () => leaveNotebook(navigation.onShowAccount!) : undefined,
    onLogout: () => leaveNotebook(navigation.onLogout),
  };

  // The Study notebook card on the Saved tab (signed-in users only).
  function notebookSection() {
    if (!user) return null;
    let body: ReactNode;
    if (notebookLoadError) body = errorAlert(notebookLoadError, () => setNotebookTries((n) => n + 1));
    else if (notebookVideos === null) body = loadingMessage('Loading study collection.');
    else body = (
      <div className="space-y-3">
        {notebookActionError && errorAlert(notebookActionError)}
        {notebookBusy && <p role="status" className="text-xs text-muted-foreground">Removing study video...</p>}
        <StudyNotebook
          videos={notebookVideos}
          removing={notebookBusy}
          onOpenVideo={(video) => leaveNotebook(() => onOpenVideo(video))}
          onRemoveVideo={removeNotebookEntry}
          onSessionExpired={onLogout}
          onDirtyChange={setNotebookDirty}
        />
      </div>
    );
    return section('study-notebook-title', 'Study notebook', <BookOpen aria-hidden="true" className="size-5 shrink-0 text-primary" />, notebookVideos?.length, body);
  }

  // The playlists on the Saved tab: the create form and one card per playlist.
  function playlistSections() {
    if (playlists === null) {
      let body: ReactNode;
      if (!user) body = signInMessage('saved videos');
      else if (playlistsError) body = errorAlert(playlistsError, onRetryPlaylists);
      else body = loadingMessage('Loading playlists…');
      return section('saved-videos-title', 'Saved videos', <Bookmark aria-hidden="true" className="size-5 text-primary" />, undefined, body);
    }
    return (
      <>
        <form className="flex gap-2" onSubmit={handleCreate}>
          <Input
            placeholder="New playlist name"
            aria-label="New playlist name"
            maxLength={MAX_PLAYLIST_NAME}
            value={newName}
            onChange={(e) => setNewName(e.target.value)}
          />
          <Button type="submit" variant="outline" disabled={busy || !newName.trim()}>
            <Plus aria-hidden="true" />
            Create playlist
          </Button>
        </form>
        {playlistError && errorAlert(playlistError)}
        {playlists.map((playlist) =>
          section(
            `playlist-${playlist.id}-title`,
            playlist.name,
            playlist.watchLater ? (
              <Bookmark aria-hidden="true" className="size-5 shrink-0 text-primary" />
            ) : (
              <ListVideo aria-hidden="true" className="size-5 shrink-0 text-primary" />
            ),
            playlist.videos.length,
            renderVideos(
              playlist.videos,
              playlist.watchLater ? 'Nothing saved for later yet. Use the bookmark button on a video.' : 'This playlist is empty.',
              (video) => (
                <Button
                  variant="ghost"
                  size="icon"
                  aria-label={`Remove ${video.title} from ${playlist.name}`}
                  disabled={busy}
                  onClick={() => void runPlaylistAction(() => onRemoveFromPlaylist(playlist.id, video.youtubeId))}
                >
                  <X aria-hidden="true" />
                </Button>
              ),
            ),
            !playlist.watchLater && (
              <Button
                variant="ghost"
                size="icon"
                aria-label={`Delete playlist ${playlist.name}`}
                disabled={busy}
                onClick={() => {
                  if (window.confirm(`Delete the playlist "${playlist.name}"? The videos stay in your feed.`)) {
                    void runPlaylistAction(() => onDeletePlaylist(playlist.id));
                  }
                }}
              >
                <Trash2 aria-hidden="true" />
              </Button>
            ),
          ),
        )}
      </>
    );
  }

  // The Saved tab: the notebook, then the playlists.
  function savedTab() {
    return <>{notebookSection()}{playlistSections()}</>;
  }

  // A video in the notebook and a playlist still counts as one saved video.
  const savedCount = user && (notebookVideos !== null || playlists !== null)
    ? new Set([
        ...(notebookVideos ?? []).map((video) => video.youtubeId),
        ...(playlists ?? []).flatMap((playlist) => playlist.videos.map((video) => video.youtubeId)),
      ]).size
    : undefined;

  const tabs: { key: Tab; label: string; count?: number }[] = [
    { key: 'saved', label: 'Saved', count: savedCount },
    ...(user ? [{ key: 'progress' as const, label: 'Learning progress' }, { key: 'review' as const, label: 'Review' }, { key: 'flashcards' as const, label: 'Flashcards' }, { key: 'mastery' as const, label: 'Mastery' }] : []),
    { key: 'liked', label: 'Liked', count: feedback?.likedVideos.length },
    { key: 'disliked', label: 'Disliked', count: feedback?.dislikedVideos.length },
  ];

  // Arrow keys, Home and End move between tabs, as screen reader users expect from a tab list.
  // Only one tab is in the Tab order. Moving doesn't switch tabs: Enter or Space does, so arrowing
  // past an open note doesn't keep asking whether to discard it.
  function moveTabFocus(event: KeyboardEvent<HTMLDivElement>) {
    const buttons = [...event.currentTarget.querySelectorAll<HTMLButtonElement>('[role="tab"]')];
    const at = buttons.indexOf(document.activeElement as HTMLButtonElement);
    if (at < 0) return;
    const last = buttons.length - 1;
    const moves: Partial<Record<string, number>> = { ArrowRight: at === last ? 0 : at + 1, ArrowLeft: at === 0 ? last : at - 1, Home: 0, End: last };
    const next = moves[event.key];
    if (next === undefined) return;
    event.preventDefault();
    buttons[next].focus();
  }

  return (
    <PageLayout
      {...guardedNavigation}
      name="your-videos"
      title="Your videos"
      description="Only you can see these lists. Click a title to watch it in your feed."
      actions={
        navigation.onShowHistory && (
          <Button variant="outline" size="sm" onClick={guardedNavigation.onShowHistory}>
            <History aria-hidden="true" />
            Watch history
          </Button>
        )
      }
    >
      {user && (
        <section aria-label="Your videos summary" className="grid grid-cols-2 gap-3 lg:grid-cols-4">
          {/* A dash until each number has loaded, so a slow request never shows a wrong 0. */}
          <StatTile icon={<Bookmark />} label="Saved videos" value={savedCount ?? '–'} hint="notebook and playlists" />
          <StatTile icon={<BookOpen />} label="Study notebook" value={notebookVideos?.length ?? '–'} hint="videos to study" />
          <StatTile icon={<ListVideo />} label="Playlists" value={playlists?.length ?? '–'} hint="including Watch later" />
          <StatTile icon={<Heart />} label="Liked" value={feedback?.likedVideos.length ?? '–'} hint="thumbs up" />
        </section>
      )}
      <div role="tablist" aria-label="Your videos" className="flex gap-1 overflow-x-auto border-b" onKeyDown={moveTabFocus}>
        {tabs.map(({ key, label, count }) => (
          <button
            key={key}
            type="button"
            role="tab"
            id={`your-videos-tab-${key}`}
            aria-selected={tab === key}
            tabIndex={tab === key ? 0 : -1}
            aria-controls="your-videos-panel"
            className={cn(
              '-mb-px cursor-pointer border-b-2 border-transparent px-4 py-2 text-sm font-medium whitespace-nowrap text-muted-foreground transition-colors duration-150 hover:text-foreground',
              tab === key && 'rounded-t-md border-primary bg-primary-soft text-primary hover:text-primary',
            )}
            onClick={() => { if (key !== tab) leaveNotebook(() => setTab(key)); }}
          >
            {label}
            {count !== undefined && <span className="ml-1.5 text-xs">({count})</span>}
          </button>
        ))}
      </div>
      <div id="your-videos-panel" role="tabpanel" aria-labelledby={`your-videos-tab-${tab}`} className="flex flex-col gap-4">
        {tab === 'saved' && savedTab()}
        {tab === 'progress' && user && <LearningProgressPanel key={user.id} onOpenVideo={onOpenVideo} onSessionExpired={onLogout} />}
        {tab === 'review' && user && <MissedQuestionsPanel key={user.id} onOpenVideo={onOpenVideo} onSessionExpired={onLogout} />}
        {tab === 'flashcards' && user && <FlashcardStudyPanel key={user.id} onSessionExpired={onLogout} />}
        {tab === 'mastery' && user && <MasteryPanel key={user.id} onSessionExpired={onLogout} />}
        {tab === 'liked' && feedbackSection('liked')}
        {tab === 'disliked' && feedbackSection('disliked')}
      </div>
    </PageLayout>
  );
}
