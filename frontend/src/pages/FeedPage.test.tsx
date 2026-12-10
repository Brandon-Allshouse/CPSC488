// @vitest-environment jsdom
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import {
  fetchFeed,
  fetchMyVideoFeedback,
  fetchTopics,
  saveMyVideoFeedback,
  type SavedVideo,
  type Video,
} from '../api/feed';
import { clearWatchHistory, fetchWatchHistory, recordWatch } from '../api/history';
import { fetchReadings, type Reading } from '../api/readings';
import { fetchFeedFlashcards } from '../api/flashcards';
import { answerQuickCheck, fetchQuickChecks, type QuickCheck } from '../api/quickChecks';
import { fetchDueQuestions, retryMissedQuestion } from '../api/missedQuestions';
import { fetchMastery, type MasteryOverview } from '../api/mastery';
import { scrollInto, useFakeIntersectionObserver, keepObserversOf } from '../test/fakeIntersectionObserver';
import { addToPlaylist, createPlaylist, fetchMyPlaylists, type Playlist } from '../api/playlists';
import { fetchSavedVideos, removeSavedVideo, saveVideo } from '../api/savedVideos';
import FeedPage, { suggestSubjects } from './FeedPage';
import UpNext from '../components/UpNext';
import { timeAgo } from '@/lib/format';
import { resetGuestVotesForTests } from '@/lib/guestVotes';

// The real timeAgo, but counted: every VideoCard render calls it once.
vi.mock('@/lib/format', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/lib/format')>();
  return { ...actual, timeAgo: vi.fn(actual.timeAgo) };
});

vi.mock('../api/studyNotes', () => ({ fetchStudyNotes: vi.fn().mockResolvedValue([]), saveStudyNote: vi.fn() }));
vi.mock('../api/missedQuestions', async (importOriginal) => ({
  ...await importOriginal<typeof import('../api/missedQuestions')>(),
  fetchDueQuestions: vi.fn(),
  retryMissedQuestion: vi.fn(),
}));

vi.mock('../api/savedVideos', () => ({
  fetchSavedVideos: vi.fn().mockResolvedValue([]),
  saveVideo: vi.fn().mockResolvedValue(undefined),
  removeSavedVideo: vi.fn().mockResolvedValue(undefined),
}));


// The admin page loads its own data; empty answers are enough to check the navigation.
vi.mock('../api/admin', () => ({
  fetchAdminStats: vi.fn().mockResolvedValue({ users: 0, bannedUsers: 0, admins: 1, videos: 0, bannedVideos: 0 }),
  searchUsers: vi.fn().mockResolvedValue([]),
  searchVideos: vi.fn().mockResolvedValue([]),
  fetchBannedVideos: vi.fn().mockResolvedValue([]),
  fetchAdminActions: vi.fn().mockResolvedValue([]),
  fetchReportedQuizzes: vi.fn().mockResolvedValue([]),
  searchReadings: vi.fn().mockResolvedValue([]),
  fetchBlockedPictures: vi.fn().mockResolvedValue([]),
  isTwoStepRequired: vi.fn(() => false),
  ADMIN_SEARCH_LIMIT: 50,
  SECURITY_LOG_SHOWN: 100,
}));

// The admin page checks two-step verification before loading anything; say it's on.
vi.mock('../api/mfa', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/mfa')>()),
  fetchMfaStatus: vi.fn().mockResolvedValue({ enabled: true, recoveryCodesLeft: 10 }),
}));

vi.mock('../api/history', () => ({
  recordWatch: vi.fn(),
  fetchWatchHistory: vi.fn(),
  removeFromWatchHistory: vi.fn(),
  clearWatchHistory: vi.fn(),
}));

vi.mock('../api/playlists', () => ({
  fetchMyPlaylists: vi.fn().mockResolvedValue([]),
  createPlaylist: vi.fn(),
  deletePlaylist: vi.fn(),
  addToPlaylist: vi.fn(),
  removeFromPlaylist: vi.fn(),
}));

vi.mock('../api/feed', () => ({
  fetchTopics: vi.fn().mockResolvedValue([
    { id: 1, name: 'Math', parentId: null },
    { id: 2, name: 'Biology', parentId: null },
  ]),
  fetchFeed: vi.fn(),
  fetchMyVideoFeedback: vi.fn(),
  saveMyVideoFeedback: vi.fn(),
}));

vi.mock('../api/readings', () => ({ fetchReadings: vi.fn() }));
vi.mock('../api/flashcards', () => ({
  fetchDeck: vi.fn().mockResolvedValue({ total: 0, due: 0, max: 500, boxes: [0, 0, 0, 0, 0], nextDueAt: null, cards: [] }),
  reviewCard: vi.fn(),
  removeFromDeck: vi.fn(),
  fetchFeedFlashcards: vi.fn().mockResolvedValue({ signedIn: false, cards: [] }),
  addToDeck: vi.fn(),
}));

// No Quick checks unless a test lines some up (see "FeedPage Quick check cards").
vi.mock('../api/quickChecks', async (load) => ({
  ...await load<typeof import('../api/quickChecks')>(),
  fetchQuickChecks: vi.fn().mockResolvedValue({ signedIn: false, checks: [] }),
  answerQuickCheck: vi.fn(),
}));

vi.mock('../api/mastery', async (load) => ({ ...await load<typeof import('../api/mastery')>(), fetchMastery: vi.fn(), startCheckpoint: vi.fn() }));

// The Up next column repeats the feed's titles; it has its own tests in UpNext.test.tsx. The
// props it gets are checked here, for the video positions with Quick reads in between.
vi.mock('../components/UpNext', () => ({ default: vi.fn(() => null) }));
vi.mock('../api/leaderboard', () => ({
  fetchLeaderboard: vi.fn().mockResolvedValue({
    weekStart: '2026-11-09T00:00:00Z',
    week: { top: [], you: null },
    allTime: { top: [], you: null },
    hidden: false,
  }),
  fetchLeaderboardVisibility: vi.fn().mockResolvedValue(true),
  setLeaderboardVisibility: vi.fn(),
}));

// The sidebar has the same buttons as the Profile menu, so pick the menu's copy.
function menuItem(name: string) {
  return within(screen.getByRole('banner')).getByRole('button', { name });
}

const testUser = { id: 1, email: 'test@sru.edu', username: 'testuser', createdAt: '2026-10-05T00:00:00Z', admin: false };

function makeVideo(n: number): Video {
  return {
    youtubeId: `video${String(n).padStart(6, '0')}`,
    title: `Test video ${n}`,
    channelTitle: 'Test Channel',
    topicId: 1,
    publishedAt: '2026-01-15T10:00:00Z',
  };
}

const noLevels: MasteryOverview = {
  maxLevel: 5, summary: { topics: 0, atLevelTwo: 0, ready: 0, needsPractice: 0 }, openCheckpoint: null, placements: [], subjects: [],
};

const onEditInterests = vi.fn();
const onLogout = vi.fn();

function renderFeed(user = testUser as typeof testUser | null) {
  const result = render(
    <FeedPage topicIds={[1, 2]} user={user} onEditInterests={onEditInterests} onLogout={onLogout}/>,
  );
  // the invisible marker at the bottom of the feed that triggers loading more
  const scrollToBottom = () => scrollInto(result.container.querySelector('.feed-sentinel')!);
  return { ...result, scrollToBottom };
}

beforeEach(() => {
  vi.clearAllMocks();
  vi.mocked(fetchSavedVideos).mockReset().mockResolvedValue([]);
  vi.mocked(saveVideo).mockReset().mockResolvedValue(undefined);
  vi.mocked(removeSavedVideo).mockReset().mockResolvedValue(undefined);
  vi.mocked(fetchMyPlaylists).mockReset().mockResolvedValue([]);
  vi.mocked(addToPlaylist).mockReset().mockResolvedValue(undefined);
  // clearAllMocks keeps queued mockResolvedValueOnce answers, so a test that stopped early would
  // hand its leftover pages to the next test. Reset fetchFeed completely instead.
  vi.mocked(fetchFeed).mockReset();
  useFakeIntersectionObserver();
  vi.mocked(fetchMyVideoFeedback).mockResolvedValue({ likedVideos: [], dislikedVideos: [] });
  vi.mocked(saveMyVideoFeedback).mockResolvedValue(undefined);
  vi.mocked(recordWatch).mockReset().mockResolvedValue(undefined);
  vi.mocked(fetchWatchHistory).mockReset().mockResolvedValue({ videos: [], limit: 25 });
  vi.mocked(fetchMyPlaylists).mockReset().mockResolvedValue([]);
  vi.mocked(addToPlaylist).mockReset().mockResolvedValue(undefined);
  vi.mocked(createPlaylist).mockReset();
  vi.mocked(fetchReadings).mockReset().mockResolvedValue([]);
  vi.mocked(fetchFeedFlashcards).mockReset().mockResolvedValue({ signedIn: false, cards: [] });
  vi.mocked(fetchDueQuestions).mockReset().mockResolvedValue([]);
  vi.mocked(fetchMastery).mockReset().mockResolvedValue(noLevels);
});

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  // guests' thumbs are kept in localStorage (or in memory when storage is blocked)
  localStorage.clear();
  resetGuestVotesForTests();
});

// lets the mocked fetchFeed promise finish and React update, without waiting for real time
async function settle() {
  await act(async () => {});
  await act(async () => {});
}

const stillFinding = { videos: [], nextPage: null, fetching: true };

describe('FeedPage', () => {
  it('keeps notebook and playlist saves independent inside one bookmark menu', async () => {
    const video = makeVideo(1);
    const watchLater: Playlist = { id: 12, name: 'Watch later', watchLater: true, videos: [] };
    vi.mocked(fetchMyPlaylists).mockResolvedValue([watchLater]);
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [video], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed();
    await act(async () => { scrollToBottom(); });
    fireEvent.click(await screen.findByRole('button', { name: 'Save video' }));
    const notebook = screen.getByRole<HTMLInputElement>('checkbox', { name: 'Study notebook' });
    fireEvent.click(notebook);
    await waitFor(() => expect(notebook.checked).toBe(true));
    await waitFor(() => expect(notebook.disabled).toBe(false));
    expect(saveVideo).toHaveBeenCalledWith(video.youtubeId);
    expect(addToPlaylist).not.toHaveBeenCalled();

    vi.mocked(fetchMyPlaylists).mockResolvedValue([
      { ...watchLater, videos: [{ youtubeId: video.youtubeId, title: video.title, creator: video.channelTitle }] },
    ]);
    const playlist = screen.getByRole<HTMLInputElement>('checkbox', { name: 'Watch later' });
    fireEvent.click(playlist);
    await waitFor(() => expect(playlist.checked).toBe(true));
    await waitFor(() => expect(notebook.disabled).toBe(false));
    expect(addToPlaylist).toHaveBeenCalledWith(12, video.youtubeId);
    expect(saveVideo).toHaveBeenCalledTimes(1);

    fireEvent.click(notebook);
    await waitFor(() => expect(notebook.checked).toBe(false));
    expect(removeSavedVideo).toHaveBeenCalledWith(video.youtubeId);
    expect(playlist.checked).toBe(true);
    expect(addToPlaylist).toHaveBeenCalledTimes(1);
    expect(screen.getByRole('button', { name: 'Saved. Change save locations' }).getAttribute('aria-pressed')).toBe('true');
  });

  it('shows a failed notebook save in its menu and can still load the next feed page', async () => {
    vi.mocked(saveVideo).mockRejectedValue(new Error('Could not save this video.'));
    vi.mocked(fetchFeed)
      .mockResolvedValueOnce({ videos: [makeVideo(1)], nextPage: 1, fetching: false })
      .mockResolvedValueOnce({ videos: [makeVideo(2)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed();
    await act(async () => { scrollToBottom(); });
    fireEvent.click(await screen.findByRole('button', { name: 'Save video' }));
    fireEvent.click(screen.getByRole('checkbox', { name: 'Study notebook' }));
    expect((await screen.findByRole('alert')).textContent).toBe('Could not save this video.');
    expect(screen.getByRole<HTMLInputElement>('checkbox', { name: 'Study notebook' }).checked).toBe(false);
    fireEvent.keyDown(document, { key: 'Escape' });
    await act(async () => { scrollToBottom(); });
    expect(await screen.findByText('Test video 2')).toBeTruthy();
    expect(addToPlaylist).not.toHaveBeenCalled();
  });

  it('hides private save actions and makes no saved-list request for guests', async () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed(null);
    scrollToBottom();
    await screen.findByText('Test video 1');
    expect(fetchSavedVideos).not.toHaveBeenCalled();
    expect(screen.queryByRole('button', { name: 'Save video' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Save' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Saved' })).toBeNull();
  });

  it('names the picked topics in the sidebar and tags each video with its topic', async () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1)], nextPage: null, fetching: false });
    renderFeed().scrollToBottom();
    await screen.findByText('Test video 1');

    const sidebar = screen.getByRole('complementary', { name: 'Sidebar' });
    expect(await within(sidebar).findByText('Math')).toBeTruthy();
    expect(within(sidebar).getByText('Biology')).toBeTruthy();
    expect(within(screen.getByRole('region', { name: 'Video summary' })).getByText('Math')).toBeTruthy();
  });

  it('shows the brain logo in the sidebar', () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    renderFeed();
    expect(screen.getByRole('img', { name: 'BrainFeed brain logo' }).classList.contains('feed-logo')).toBe(true);
  });

  it('shows the brain logo beside the BrainFeed header', () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    renderFeed();
    const brand = screen.getByText('BrainFeed').parentElement!;
    expect(brand.classList.contains('feed-brand')).toBe(true);
    expect(brand.querySelector('.feed-brand-logo')).toBeTruthy();
  });

  it('moves between videos with the arrow keys and J/K', () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    const { container } = renderFeed();
    const list = container.querySelector('.feed-list')!;
    const scrollBy = vi.fn();
    Object.defineProperty(list, 'clientHeight', { value: 600 });
    Object.defineProperty(list, 'scrollBy', { value: scrollBy });

    fireEvent.keyDown(document.body, { key: 'ArrowDown' });
    fireEvent.keyDown(document.body, { key: 'j' });
    fireEvent.keyDown(document.body, { key: 'ArrowUp' });
    fireEvent.keyDown(document.body, { key: 'k' });

    expect(scrollBy.mock.calls.map(([options]) => options.top)).toEqual([600, 600, -600, -600]);
  });

  it('ignores the shortcut keys while typing or with Ctrl held', () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    const { container } = renderFeed();
    const list = container.querySelector('.feed-list')!;
    const scrollBy = vi.fn();
    Object.defineProperty(list, 'scrollBy', { value: scrollBy });
    const input = document.createElement('input');
    document.body.appendChild(input);

    fireEvent.keyDown(input, { key: 'j' });
    fireEvent.keyDown(document.body, { key: 'ArrowDown', ctrlKey: true });
    fireEvent.keyDown(document.body, { key: 'x' });

    expect(scrollBy).not.toHaveBeenCalled();
    input.remove();
  });

  it('turns the shortcut keys off while another page is open', () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    renderFeed();
    fireEvent.click(screen.getByText('Profile'));
    fireEvent.click(menuItem('Leaderboard'));
    // the feed list isn't on screen anymore, so a key press must not throw or scroll anything
    expect(() => fireEvent.keyDown(document.body, { key: 'ArrowDown' })).not.toThrow();
  });

  it('scrolls the feed up and down when the navigation buttons are pressed', () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    const { container } = renderFeed();
    const list = container.querySelector('.feed-list')!;
    const scrollBy = vi.fn();
    Object.defineProperty(list, 'clientHeight', { value: 600 });
    Object.defineProperty(list, 'scrollBy', { value: scrollBy });

    fireEvent.click(screen.getByRole('button', { name: 'Scroll up' }));
    fireEvent.click(screen.getByRole('button', { name: 'Scroll down' }));

    expect(scrollBy).toHaveBeenNthCalledWith(1, { top: -600, behavior: 'smooth' });
    expect(scrollBy).toHaveBeenNthCalledWith(2, { top: 600, behavior: 'smooth' });
  });

  it('jumps instead of gliding for people who turned off motion', () => {
    vi.stubGlobal('matchMedia', (query: string) => ({ matches: query === '(prefers-reduced-motion: reduce)' }));
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    const { container } = renderFeed();
    const list = container.querySelector('.feed-list')!;
    const scrollBy = vi.fn();
    Object.defineProperty(list, 'clientHeight', { value: 600 });
    Object.defineProperty(list, 'scrollBy', { value: scrollBy });

    fireEvent.click(screen.getByRole('button', { name: 'Scroll down' }));

    expect(scrollBy).toHaveBeenCalledWith({ top: 600, behavior: 'auto' });
    vi.unstubAllGlobals();
  });

  it("says the sidebar topics couldn't load instead of loading forever", async () => {
    vi.mocked(fetchTopics).mockRejectedValueOnce(new Error('offline'));
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    renderFeed();

    const sidebar = screen.getByRole('complementary', { name: 'Sidebar' });
    expect(await within(sidebar).findByText("Couldn't load your topics.")).toBeTruthy();
    expect(within(sidebar).queryByText('Loading topics…')).toBeNull();
  });

  it('loads the first page when the feed opens', async () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1), makeVideo(2)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed();
    scrollToBottom();

    expect(await screen.findByText('Test video 1')).toBeTruthy();
    expect(screen.getByText('Test video 2')).toBeTruthy();
    expect(fetchFeed).toHaveBeenCalledWith([1, 2], expect.any(Number), 0, undefined, null, 'any');
  });

  it("sends the first page's asOf with the next pages, so mastery boosts stay put", async () => {
    vi.mocked(fetchFeed)
      .mockResolvedValueOnce({ videos: [makeVideo(1)], nextPage: 1, fetching: false, asOf: 1765022400000 })
      .mockResolvedValueOnce({ videos: [{ ...makeVideo(2), boost: 'Toward level 3' }], nextPage: null, fetching: false, asOf: 1765022400000 });
    const { scrollToBottom } = renderFeed();
    await act(async () => { scrollToBottom(); });
    await screen.findByText('Test video 1');
    await act(async () => { scrollToBottom(); });
    expect(await screen.findByText('Toward level 3')).toBeTruthy();
    expect(fetchFeed).toHaveBeenLastCalledWith([1, 2], expect.any(Number), 1, undefined, 1765022400000, 'any');
  });

  it('picking Shorts starts the feed again with only short videos and remembers the choice', async () => {
    vi.mocked(fetchFeed)
      .mockResolvedValueOnce({ videos: [makeVideo(1)], nextPage: 1, fetching: false, asOf: 1765022400000 })
      .mockResolvedValueOnce({ videos: [makeVideo(2)], nextPage: null, fetching: false, asOf: 1765022500000 });
    const { scrollToBottom } = renderFeed();
    await act(async () => { scrollToBottom(); });
    await screen.findByText('Test video 1');

    const group = screen.getByRole('group', { name: 'Video length' });
    expect(within(group).getByRole<HTMLInputElement>('radio', { name: /^Any/ }).checked).toBe(true);
    fireEvent.click(within(group).getByRole('radio', { name: /^Shorts/ }));
    await act(async () => { scrollToBottom(); });

    expect(await screen.findByText('Test video 2')).toBeTruthy();
    // a new feed: page 0 again, without the old asOf, and the old videos are gone
    expect(fetchFeed).toHaveBeenLastCalledWith([1, 2], expect.any(Number), 0, undefined, null, 'short');
    expect(screen.queryByText('Test video 1')).toBeNull();
    expect(within(group).getByRole<HTMLInputElement>('radio', { name: /^Shorts/ }).checked).toBe(true);
    expect(localStorage.getItem('brainfeed-feed-length')).toBe('short');
  });

  it('opens with the length picked last time, for guests too', async () => {
    localStorage.setItem('brainfeed-feed-length', 'long');
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed(null);
    await act(async () => { scrollToBottom(); });
    await screen.findByText('Test video 1');
    expect(fetchFeed).toHaveBeenCalledWith([1, 2], expect.any(Number), 0, { disliked: [], liked: [] }, null, 'long');
    expect(screen.getByRole<HTMLInputElement>('radio', { name: /^Long/ }).checked).toBe(true);
  });

  it('throws away a page that was still loading for the old length', async () => {
    let finishOld: (page: { videos: Video[]; nextPage: number | null; fetching: boolean }) => void = () => {};
    vi.mocked(fetchFeed)
      .mockImplementationOnce(() => new Promise((resolve) => { finishOld = resolve; }))
      .mockResolvedValueOnce({ videos: [makeVideo(2)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed();
    await act(async () => { scrollToBottom(); });
    fireEvent.click(screen.getByRole('radio', { name: /^Long/ }));
    await act(async () => { finishOld({ videos: [makeVideo(1)], nextPage: 1, fetching: false }); });
    await act(async () => { scrollToBottom(); });
    expect(await screen.findByText('Test video 2')).toBeTruthy();
    expect(screen.queryByText('Test video 1')).toBeNull();
    expect(fetchFeed).toHaveBeenLastCalledWith([1, 2], expect.any(Number), 0, undefined, null, 'long');
  });

  it('opens the notebook through Your videos instead of a separate Saved page', async () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    vi.mocked(fetchSavedVideos).mockResolvedValue([{ ...makeVideo(91), title: 'Notebook lesson' }]);
    renderFeed();
    fireEvent.click(screen.getByText('Profile'));
    expect(screen.queryByRole('button', { name: 'Saved' })).toBeNull();
    fireEvent.click(menuItem('Your videos'));
    expect(await screen.findByRole('heading', { name: 'Your videos' })).toBeTruthy();
    expect(await within(screen.getByRole('region', { name: 'Study notebook' })).findByRole('button', { name: 'Notebook lesson' })).toBeTruthy();
  });

  it('opens My flashcards from the Profile menu', async () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    renderFeed();
    fireEvent.click(screen.getByText('Profile'));
    fireEvent.click(menuItem('Flashcards'));
    expect(await screen.findByRole('heading', { name: 'Your videos' })).toBeTruthy();
    expect(screen.getByRole('tab', { name: 'Flashcards' }).getAttribute('aria-selected')).toBe('true');
    expect(await screen.findByText(/No flashcards yet/)).toBeTruthy();
  });

  it('updates the feed bookmark after removing a notebook video from Your videos', async () => {
    const video = makeVideo(1);
    vi.mocked(fetchSavedVideos).mockResolvedValue([video]);
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [video], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed();
    await act(async () => { scrollToBottom(); });
    expect(await screen.findByRole('button', { name: 'Saved. Change save locations' })).toBeTruthy();
    fireEvent.click(screen.getByText('Profile'));
    fireEvent.click(menuItem('Your videos'));
    const notebook = await screen.findByRole('region', { name: 'Study notebook' });
    const remove = await within(notebook).findByRole<HTMLButtonElement>('button', { name: 'Remove Test video 1 from Study notebook' });
    await waitFor(() => expect(remove.disabled).toBe(false));
    fireEvent.click(remove);
    await waitFor(() => expect(within(notebook).queryByRole('button', { name: 'Test video 1' })).toBeNull());
    expect(removeSavedVideo).toHaveBeenCalledWith(video.youtubeId);
    fireEvent.click(screen.getByRole('button', { name: 'Back to feed' }));
    expect(screen.getByRole('button', { name: 'Save video' }).getAttribute('aria-pressed')).toBe('false');
  });

  it('loads saved choices and persists a changed video choice', async () => {
    const savedVideo: SavedVideo = {
      youtubeId: 'video000001',
      title: 'Test video 1',
      creator: 'Test Channel',
    };
    vi.mocked(fetchMyVideoFeedback).mockResolvedValue({ likedVideos: [savedVideo], dislikedVideos: [] });
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed();

    scrollToBottom();
    const like = await screen.findByRole('button', { name: 'I liked this video' });
    await waitFor(() => expect(like.getAttribute('aria-pressed')).toBe('true'));
    expect(like.getAttribute('aria-pressed')).toBe('true');
    fireEvent.click(like);
    await vi.waitFor(() => expect(saveMyVideoFeedback).toHaveBeenCalledWith('video000001', null));
    await waitFor(() => expect(like.getAttribute('aria-pressed')).toBe('false'));
  });

  it('shows a failed thumbs save on that video and keeps the old choice', async () => {
    vi.mocked(saveMyVideoFeedback).mockRejectedValue(new ApiError(500, 'Something went wrong on our end.'));
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed();
    scrollToBottom();

    const like = await screen.findByRole('button', { name: 'I liked this video' });
    fireEvent.click(like);
    const card = like.closest('article')!;
    expect((await within(card).findByRole('alert')).textContent).toBe('Something went wrong on our end.');
    expect(like.getAttribute('aria-pressed')).toBe('false');
    expect(onLogout).not.toHaveBeenCalled();
  });

  it('sends the user to log in again if their session expired while saving a thumbs choice', async () => {
    vi.mocked(saveMyVideoFeedback).mockRejectedValue(new ApiError(401, 'Not logged in.'));
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed();
    scrollToBottom();

    fireEvent.click(await screen.findByRole('button', { name: 'I liked this video' }));
    await vi.waitFor(() => expect(onLogout).toHaveBeenCalled());
  });

  it("says so when the user's likes and dislikes couldn't load, but still shows the feed", async () => {
    vi.mocked(fetchMyVideoFeedback).mockRejectedValue(new ApiError(500, 'Something went wrong on our end.'));
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed();
    scrollToBottom();

    expect((await screen.findByRole('alert')).textContent).toBe('Something went wrong on our end.');
    expect(await screen.findByText('Test video 1')).toBeTruthy();
  });

  it("keeps a guest's thumbs in the browser and starts the order again with them", async () => {
    vi.mocked(fetchFeed)
      .mockResolvedValueOnce({ videos: [makeVideo(1)], nextPage: 1, fetching: false })
      .mockResolvedValueOnce({ videos: [makeVideo(2)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed(null);
    scrollToBottom();

    const dislike = await screen.findByRole('button', { name: "I didn't really like this video" });
    fireEvent.click(dislike);
    await waitFor(() => expect(dislike.getAttribute('aria-pressed')).toBe('true'));
    expect(onLogout).not.toHaveBeenCalled();
    expect(saveMyVideoFeedback).not.toHaveBeenCalled();
    expect(JSON.parse(localStorage.getItem('brainfeed-guest-votes')!)).toEqual({ disliked: ['video000001'], liked: [] });

    // the vote reorders the feed, so the next request is page 0 again, with the same seed
    scrollToBottom();
    await screen.findByText('Test video 2');
    const seed = vi.mocked(fetchFeed).mock.calls[0][1];
    expect(fetchFeed).toHaveBeenLastCalledWith([1, 2], seed, 0, { disliked: ['video000001'], liked: [] }, null, 'any');
    // the disliked card stays, so the choice can be undone
    expect(screen.getByText('Test video 1')).toBeTruthy();
  });

  it("drops a guest's cleared vote from the next request", async () => {
    localStorage.setItem('brainfeed-guest-votes', JSON.stringify({ disliked: ['video000001'], liked: [] }));
    vi.mocked(fetchFeed)
      .mockResolvedValueOnce({ videos: [makeVideo(1)], nextPage: 1, fetching: false })
      .mockResolvedValueOnce({ videos: [makeVideo(2)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed(null);
    scrollToBottom();

    const dislike = await screen.findByRole('button', { name: "I didn't really like this video" });
    await waitFor(() => expect(dislike.getAttribute('aria-pressed')).toBe('true'));
    fireEvent.click(dislike);
    await waitFor(() => expect(dislike.getAttribute('aria-pressed')).toBe('false'));
    scrollToBottom();
    await screen.findByText('Test video 2');
    expect(fetchFeed).toHaveBeenLastCalledWith([1, 2], expect.any(Number), 0, { disliked: [], liked: [] }, null, 'any');
  });

  it('starts the order again after a signed-in vote, without sending browser votes', async () => {
    vi.mocked(fetchFeed)
      .mockResolvedValueOnce({ videos: [makeVideo(1)], nextPage: 1, fetching: false })
      .mockResolvedValueOnce({ videos: [makeVideo(1), makeVideo(2)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed();
    scrollToBottom();

    fireEvent.click(await screen.findByRole('button', { name: "I didn't really like this video" }));
    await vi.waitFor(() => expect(saveMyVideoFeedback).toHaveBeenCalledWith('video000001', 'disliked'));
    // let the save finish so the feed has moved back to page 0 (a real observer fires again then)
    await settle();
    scrollToBottom();
    await screen.findByText('Test video 2');
    expect(vi.mocked(fetchFeed).mock.calls[1]).toEqual([[1, 2], vi.mocked(fetchFeed).mock.calls[0][1], 0, undefined, null, 'any']);
    // page 0 came back with video 1 again, and it's only shown once
    expect(screen.getAllByText('Test video 1')).toHaveLength(1);
  });

  it('deletes guest votes from the browser when someone signs in', async () => {
    localStorage.setItem('brainfeed-guest-votes', JSON.stringify({ disliked: ['video000009'], liked: [] }));
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1)], nextPage: null, fetching: false });
    renderFeed();
    await waitFor(() => expect(localStorage.getItem('brainfeed-guest-votes')).toBeNull());
  });

  it("shows a guest's earlier thumbs when the feed opens", async () => {
    localStorage.setItem('brainfeed-guest-votes', JSON.stringify({ disliked: [], liked: ['video000001'] }));
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed(null);
    scrollToBottom();

    const like = await screen.findByRole('button', { name: 'I liked this video' });
    await waitFor(() => expect(like.getAttribute('aria-pressed')).toBe('true'));
    expect(fetchFeed).toHaveBeenCalledWith([1, 2], expect.any(Number), 0, { disliked: [], liked: ['video000001'] }, null, 'any');
  });

  it("never sends browser votes for a signed-in user, whose votes are on the server", async () => {
    localStorage.setItem('brainfeed-guest-votes', JSON.stringify({ disliked: ['video000009'], liked: [] }));
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed();
    scrollToBottom();

    await screen.findByText('Test video 1');
    expect(vi.mocked(fetchFeed).mock.calls[0]).toEqual([[1, 2], expect.any(Number), 0, undefined, null, 'any']);
  });

    it('loads the next page when scrolling to the bottom, with the same seed', async () => {
    vi.mocked(fetchFeed)
      .mockResolvedValueOnce({ videos: [makeVideo(1)], nextPage: 1, fetching: false })
      .mockResolvedValueOnce({ videos: [makeVideo(2)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed();

    await act(async () => {
      scrollToBottom();
    });
    expect(await screen.findByText('Test video 1')).toBeTruthy();

    await act(async () => {
      scrollToBottom();
    });
    expect(await screen.findByText('Test video 2')).toBeTruthy();

    expect(fetchFeed).toHaveBeenCalledTimes(2);

    const firstSeed = vi.mocked(fetchFeed).mock.calls[0][1];
    expect(vi.mocked(fetchFeed).mock.calls[1]).toEqual([[1, 2], firstSeed, 1, undefined, null, 'any']);
  });

  it('keeps loading more videos after visiting another page and coming back', async () => {
    vi.mocked(fetchFeed)
      .mockResolvedValueOnce({ videos: [makeVideo(1)], nextPage: 1, fetching: false })
      .mockResolvedValueOnce({ videos: [makeVideo(2)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed();
    scrollToBottom();
    await screen.findByText('Test video 1');

    fireEvent.click(screen.getByText('Profile'));
    fireEvent.click(menuItem('Leaderboard'));
    fireEvent.click(await screen.findByRole('button', { name: 'Back to feed' }));

    // the bottom marker is a new element now, and it still has to trigger the next page
    scrollToBottom();
    expect(await screen.findByText('Test video 2')).toBeTruthy();
  });

  it('stops asking for more after the last page', async () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed();
    scrollToBottom();
    await screen.findByText('Test video 1');

    scrollToBottom();
    expect(fetchFeed).toHaveBeenCalledTimes(1);
  });

  it('says so when there are no videos yet', async () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed();
    scrollToBottom();
    expect(await screen.findByText('No videos for these topics yet.')).toBeTruthy();
  });

  it('says it is finding videos for new topics and checks again until they show up', async () => {
    // this was the bug: newly picked topics just said "no videos" until the next hourly fetch
    vi.useFakeTimers();
    vi.mocked(fetchFeed)
      .mockResolvedValueOnce(stillFinding)
      .mockResolvedValueOnce({ videos: [makeVideo(1)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed();
    scrollToBottom();
    await settle();

    expect(screen.getByRole('status').textContent).toContain('Finding videos for these topics');
    expect(screen.queryByText('No videos for these topics yet.')).toBeNull();

    await act(async () => {
      vi.advanceTimersByTime(3000);
    });
    await settle();

    expect(screen.getByText('Test video 1')).toBeTruthy();
    expect(screen.queryByRole('status')).toBeNull();
    expect(vi.mocked(fetchFeed).mock.calls[1][2]).toBe(0);
  });

  it('only keeps one finding check going when the scroll marker fires again while waiting', async () => {
    vi.useFakeTimers();
    vi.mocked(fetchFeed).mockResolvedValue(stillFinding);
    const { scrollToBottom } = renderFeed();
    scrollToBottom();
    await settle();
    // second trigger a second later, while the first 3 second re-check is still waiting
    await act(async () => {
      vi.advanceTimersByTime(1000);
    });
    scrollToBottom();
    await settle();
    expect(fetchFeed).toHaveBeenCalledTimes(2);

    // t = 3s: the first re-check would fire here if it hadn't been cancelled
    await act(async () => {
      vi.advanceTimersByTime(2000);
    });
    await settle();
    expect(fetchFeed).toHaveBeenCalledTimes(2);
    // t = 4s: the one remaining re-check
    await act(async () => {
      vi.advanceTimersByTime(1000);
    });
    await settle();
    expect(fetchFeed).toHaveBeenCalledTimes(3);
  });

  it("doesn't re-render every video card when the feed scrolls to the next video", async () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1), makeVideo(2), makeVideo(3)], nextPage: null, fetching: false });
    const { container, scrollToBottom } = renderFeed();
    scrollToBottom();
    await screen.findByText('Test video 3');
    await settle();

    const list = container.querySelector<HTMLElement>('#feed-list')!;
    Object.defineProperty(list, 'clientHeight', { value: 500, configurable: true });
    const rendersBefore = vi.mocked(timeAgo).mock.calls.length;
    list.scrollTop = 500;
    fireEvent.scroll(list);
    list.scrollTop = 1000;
    fireEvent.scroll(list);

    expect(vi.mocked(timeAgo).mock.calls.length).toBe(rendersBefore);
  });

  it('gives up after a minute and says there are no videos yet', async () => {
    vi.useFakeTimers();
    vi.mocked(fetchFeed).mockResolvedValue(stillFinding);
    const { scrollToBottom } = renderFeed();
    scrollToBottom();
    await settle();

    for (let i = 0; i < 20; i++) {
      await act(async () => {
        vi.advanceTimersByTime(3000);
      });
      await settle();
    }

    expect(screen.getByText('No videos for these topics yet.')).toBeTruthy();
    // the first try plus 20 checks
    expect(fetchFeed).toHaveBeenCalledTimes(21);
  });

  it('stops checking once the user leaves the feed', async () => {
    vi.useFakeTimers();
    vi.mocked(fetchFeed).mockResolvedValue(stillFinding);
    const { scrollToBottom, unmount } = renderFeed();
    scrollToBottom();
    await settle();

    unmount();
    await act(async () => {
      vi.advanceTimersByTime(30000);
    });

    expect(fetchFeed).toHaveBeenCalledTimes(1);
  });

  it('stops checking when the user leaves while a check is still waiting for its answer', async () => {
    vi.useFakeTimers();
    type Page = Awaited<ReturnType<typeof fetchFeed>>;
    let answer: (page: Page) => void = () => undefined;
    vi.mocked(fetchFeed)
      .mockImplementationOnce(() => new Promise<Page>((resolve) => (answer = resolve)))
      .mockResolvedValue(stillFinding);
    const { scrollToBottom, unmount } = renderFeed();
    scrollToBottom();
    await settle();

    unmount();
    await act(async () => answer(stillFinding));
    await act(async () => {
      vi.advanceTimersByTime(30000);
    });

    expect(fetchFeed).toHaveBeenCalledTimes(1);
  });

  it('never shows the same video twice', async () => {
    // new videos can be added while scrolling, which can push one onto the next page too
    vi.mocked(fetchFeed)
      .mockResolvedValueOnce({ videos: [makeVideo(1), makeVideo(2)], nextPage: 1, fetching: false })
      .mockResolvedValueOnce({ videos: [makeVideo(2), makeVideo(3)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed();
    scrollToBottom();
    await screen.findByText('Test video 1');
    scrollToBottom();
    await screen.findByText('Test video 3');

    expect(screen.getAllByText('Test video 2').length).toBe(1);
  });

  it('shows an error and can try again', async () => {
    vi.mocked(fetchFeed)
      .mockRejectedValueOnce(new Error('Request failed (502)'))
      .mockResolvedValueOnce({ videos: [makeVideo(1)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed();
    scrollToBottom();

    expect((await screen.findByRole('alert')).textContent).toBe('Request failed (502)');
    fireEvent.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByText('Test video 1')).toBeTruthy();
  });

  it('keeps the videos already loaded when the next page is rate limited, and waits for Try again', async () => {
    vi.mocked(fetchFeed)
      .mockResolvedValueOnce({ videos: [makeVideo(1)], nextPage: 1, fetching: false })
      .mockRejectedValueOnce(new ApiError(429, 'Too many requests. Wait a minute and try again.'))
      .mockResolvedValueOnce({ videos: [makeVideo(2)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed();
    scrollToBottom();
    await screen.findByText('Test video 1');
    scrollToBottom();

    expect((await screen.findByRole('alert')).textContent).toBe('Too many requests. Wait a minute and try again.');
    expect(screen.getByText('Test video 1')).toBeTruthy();
    // scrolling again doesn't keep asking while the error shows
    scrollToBottom();
    await settle();
    expect(fetchFeed).toHaveBeenCalledTimes(2);

    fireEvent.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByText('Test video 2')).toBeTruthy();
  });

  it("doesn't ask again for a scroll that arrives just as the page fails", async () => {
    vi.mocked(fetchFeed)
      .mockResolvedValueOnce({ videos: [makeVideo(1)], nextPage: 1, fetching: false })
      .mockRejectedValueOnce(new ApiError(429, 'Too many requests. Wait a minute and try again.'));
    const { scrollToBottom, container } = renderFeed();
    scrollToBottom();
    await screen.findByText('Test video 1');
    const lateScroll = keepObserversOf(container.querySelector('.feed-sentinel')!);
    scrollToBottom();
    await screen.findByRole('alert');

    lateScroll();
    await settle();
    expect(fetchFeed).toHaveBeenCalledTimes(2);
  });

  it('shows the username and sign out action in the profile menu', () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    renderFeed();
    fireEvent.click(screen.getByText('Profile'));
    expect(screen.getByText('testuser')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Sign out' }));
    expect(onLogout).toHaveBeenCalled();
  });

  it('opens the leaderboard and returns to the feed', async () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    renderFeed();

    fireEvent.click(screen.getByText('Profile'));
    fireEvent.click(menuItem('Leaderboard'));

    expect(await screen.findByRole('heading', { name: 'Leaderboard' })).toBeTruthy();
    expect(await screen.findByText('Nobody has points this week')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Update leaderboard' })).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Back to feed' }));
    expect(menuItem('Interests')).toBeTruthy();
  });

  it('opens the Account page from the Profile menu and comes back', async () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    renderFeed();

    fireEvent.click(screen.getByText('Profile'));
    fireEvent.click(menuItem('Account'));

    expect(await screen.findByRole('heading', { name: 'Account' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Delete my account' })).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Back to feed' }));
    expect(screen.queryByRole('heading', { name: 'Account' })).toBeNull();
  });

  it('lets an admin open the admin page and come back', async () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    renderFeed({ ...testUser, admin: true });

    fireEvent.click(screen.getByText('Profile'));
    fireEvent.click(menuItem('Admin'));

    expect(await screen.findByRole('heading', { name: 'Admin' })).toBeTruthy();
    // the admin page opens on its Users tab
    expect(await screen.findByText('No users found.')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Back to feed' }));
    expect(screen.queryByRole('heading', { name: 'Admin' })).toBeNull();
  });

  // jsdom has no scrollIntoView, so record which elements were scrolled to.
  function trackScrollIntoView() {
    const scrolledTo: Element[] = [];
    Element.prototype.scrollIntoView = function (this: Element) {
      scrolledTo.push(this);
    };
    return scrolledTo;
  }

  async function openFromYourVideos(title: string) {
    fireEvent.click(screen.getByText('Profile'));
    fireEvent.click(menuItem('Your videos'));
    fireEvent.click(screen.getByRole('tab', { name: /^Liked/ }));
    fireEvent.click(await screen.findByRole('button', { name: title }));
  }

  it('opens a liked video that is already in the feed and scrolls to it', async () => {
    const scrolledTo = trackScrollIntoView();
    vi.mocked(fetchMyVideoFeedback).mockResolvedValue({
      likedVideos: [{ youtubeId: 'video000002', title: 'Test video 2', creator: 'Test Channel' }],
      dislikedVideos: [],
    });
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1), makeVideo(2)], nextPage: null, fetching: false });
    const { container, scrollToBottom } = renderFeed();
    scrollToBottom();
    await screen.findByText('Test video 2');

    await openFromYourVideos('Test video 2');

    // back on the feed, with the same two videos and no copy
    expect(container.querySelectorAll('article')).toHaveLength(2);
    const card = container.querySelector('#video-video000002')!;
    expect(scrolledTo).toEqual([card]);
    expect(card.getAttribute('data-highlighted')).toBe('true');
  });

  it('puts a liked video at the top of the feed when it was not loaded yet', async () => {
    const scrolledTo = trackScrollIntoView();
    vi.mocked(fetchMyVideoFeedback).mockResolvedValue({
      likedVideos: [{ youtubeId: 'video000009', title: 'Saved video', creator: 'Saved Channel' }],
      dislikedVideos: [],
    });
    vi.mocked(fetchFeed)
      .mockResolvedValueOnce({ videos: [makeVideo(1)], nextPage: 1, fetching: false })
      .mockResolvedValueOnce({ videos: [makeVideo(9), makeVideo(10)], nextPage: null, fetching: false });
    const { container, scrollToBottom } = renderFeed();
    scrollToBottom();
    await screen.findByText('Test video 1');

    await openFromYourVideos('Saved video');

    const cards = container.querySelectorAll('article');
    expect(cards[0].id).toBe('video-video000009');
    expect(within(cards[0] as HTMLElement).getByText('Saved video')).toBeTruthy();
    expect(within(cards[0] as HTMLElement).getByText('Saved Channel')).toBeTruthy();
    expect(scrolledTo).toEqual([cards[0]]);

    // the next page has the same video in it, but it isn't shown a second time
    scrollToBottom();
    await screen.findByText('Test video 10');
    expect(container.querySelectorAll('#video-video000009')).toHaveLength(1);
  });

  it('stops outlining the opened video after a few seconds', async () => {
    trackScrollIntoView();
    vi.mocked(fetchMyVideoFeedback).mockResolvedValue({
      likedVideos: [{ youtubeId: 'video000001', title: 'Test video 1', creator: 'Test Channel' }],
      dislikedVideos: [],
    });
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1)], nextPage: null, fetching: false });
    const { container, scrollToBottom } = renderFeed();
    scrollToBottom();
    await screen.findByText('Test video 1');
    fireEvent.click(screen.getByText('Profile'));
    fireEvent.click(menuItem('Your videos'));
    fireEvent.click(screen.getByRole('tab', { name: /^Liked/ }));
    const title = await screen.findByRole('button', { name: 'Test video 1' });

    vi.useFakeTimers();
    fireEvent.click(title);
    const card = container.querySelector('#video-video000001')!;
    expect(card.getAttribute('data-highlighted')).toBe('true');
    act(() => {
      vi.advanceTimersByTime(3000);
    });
    expect(card.hasAttribute('data-highlighted')).toBe(false);
  });

  it("doesn't jump back to the opened video when returning to the feed later", async () => {
    const scrolledTo = trackScrollIntoView();
    vi.mocked(fetchMyVideoFeedback).mockResolvedValue({
      likedVideos: [{ youtubeId: 'video000001', title: 'Test video 1', creator: 'Test Channel' }],
      dislikedVideos: [],
    });
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed();
    scrollToBottom();
    await screen.findByText('Test video 1');
    await openFromYourVideos('Test video 1');
    expect(scrolledTo).toHaveLength(1);

    fireEvent.click(screen.getByText('Profile'));
    fireEvent.click(menuItem('Leaderboard'));
    fireEvent.click(await screen.findByRole('button', { name: 'Back to feed' }));
    expect(scrolledTo).toHaveLength(1);
  });

  it('scrolls back to the first video when the BrainFeed logo is clicked on the feed', () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    const { container } = renderFeed();
    const scrollTo = vi.fn();
    Object.defineProperty(container.querySelector('.feed-list')!, 'scrollTo', { value: scrollTo });

    fireEvent.click(screen.getByRole('button', { name: 'BrainFeed, go to your feed' }));
    expect(scrollTo).toHaveBeenCalledWith({ top: 0, behavior: 'smooth' });
  });

  it('comes back to the feed when the BrainFeed logo is clicked on another page', async () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    renderFeed();
    fireEvent.click(screen.getByText('Profile'));
    fireEvent.click(menuItem('Leaderboard'));
    expect(await screen.findByRole('heading', { name: 'Leaderboard' })).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: 'BrainFeed, go to your feed' }));
    expect(screen.queryByRole('heading', { name: 'Leaderboard' })).toBeNull();
    expect(screen.getByRole('button', { name: 'Scroll down' })).toBeTruthy();
  });

  it('shows the signed-in user liked and disliked videos and returns to the feed', async () => {
    vi.mocked(fetchMyVideoFeedback).mockResolvedValue({
      likedVideos: [{ youtubeId: 'video000001', title: 'Liked title', creator: 'Liked creator' }],
      dislikedVideos: [{ youtubeId: 'video000002', title: 'Disliked title', creator: 'Disliked creator' }],
    });
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    renderFeed();

    fireEvent.click(screen.getByText('Profile'));
    fireEvent.click(menuItem('Your videos'));

    expect(await screen.findByRole('heading', { name: 'Your videos' })).toBeTruthy();
    fireEvent.click(screen.getByRole('tab', { name: /^Liked/ }));
    expect(await screen.findByText('Liked title')).toBeTruthy();
    expect(screen.getByText('Liked creator')).toBeTruthy();
    expect(screen.getAllByRole('columnheader').map((header) => header.textContent)).toEqual(['Title', 'Creator']);

    fireEvent.click(screen.getByRole('tab', { name: /^Disliked/ }));
    expect(screen.getByRole('heading', { name: 'Disliked videos' })).toBeTruthy();
    expect(screen.getByText('Disliked title')).toBeTruthy();
    expect(screen.getByText('Disliked creator')).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: 'Back to feed' }));
    expect(screen.getByText('Profile')).toBeTruthy();
  });

  it('does not request or reveal saved videos to a guest', () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    renderFeed(null);

    fireEvent.click(screen.getByText('Profile'));
    fireEvent.click(menuItem('Your videos'));

    expect(screen.getByText('Sign in to see your saved videos.')).toBeTruthy();
    fireEvent.click(screen.getByRole('tab', { name: /^Liked/ }));
    expect(screen.getByText('Sign in to see your liked videos.')).toBeTruthy();
    expect(fetchMyVideoFeedback).not.toHaveBeenCalled();
    expect(fetchMyPlaylists).not.toHaveBeenCalled();
  });

  it('has no Save button for guests', async () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed(null);
    scrollToBottom();
    await screen.findByText('Test video 1');
    expect(screen.queryByRole('button', { name: 'Save video' })).toBeNull();
  });

  it('saves a video to Watch later and shows it as saved', async () => {
    const watchLater: Playlist = { id: 1, name: 'Watch later', watchLater: true, videos: [] };
    const saved: Playlist = { ...watchLater, videos: [{ youtubeId: 'video000001', title: 'Test video 1', creator: 'Test Channel' }] };
    vi.mocked(fetchMyPlaylists).mockResolvedValueOnce([watchLater]).mockResolvedValue([saved]);
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed();
    scrollToBottom();

    fireEvent.click(await screen.findByRole('button', { name: 'Save video' }));
    fireEvent.click(screen.getByRole('checkbox', { name: 'Watch later' }));

    expect(await screen.findByRole('button', { name: 'Saved. Change save locations' })).toBeTruthy();
    expect(addToPlaylist).toHaveBeenCalledWith(1, 'video000001');
  });

  it('still shows a new playlist if saving the video into it fails', async () => {
    const watchLater: Playlist = { id: 1, name: 'Watch later', watchLater: true, videos: [] };
    const biology: Playlist = { id: 2, name: 'Biology', watchLater: false, videos: [] };
    vi.mocked(fetchMyPlaylists).mockResolvedValueOnce([watchLater]).mockResolvedValue([watchLater, biology]);
    vi.mocked(createPlaylist).mockResolvedValue(biology);
    vi.mocked(addToPlaylist).mockRejectedValue(new Error('Video not found.'));
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed();
    scrollToBottom();

    fireEvent.click(await screen.findByRole('button', { name: 'Save video' }));
    fireEvent.change(screen.getByRole('textbox', { name: 'New playlist name' }), { target: { value: 'Biology' } });
    fireEvent.click(screen.getByRole('button', { name: 'Create playlist' }));

    expect((await screen.findByRole('alert')).textContent).toBe('Video not found.');
    expect(await screen.findByRole('checkbox', { name: 'Biology' })).toBeTruthy();
  });

  it("tells the user on Your videos when their playlists couldn't load", async () => {
    vi.mocked(fetchMyPlaylists).mockRejectedValue(new Error('Server error'));
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    renderFeed();

    fireEvent.click(screen.getByText('Profile'));
    fireEvent.click(menuItem('Your videos'));

    expect((await screen.findByRole('alert')).textContent).toContain('Server error');
  });

  it('loads the playlists again from Try again on Your videos', async () => {
    const watchLater: Playlist = { id: 1, name: 'Watch later', watchLater: true, videos: [] };
    vi.mocked(fetchMyPlaylists).mockRejectedValueOnce(new Error('Server error')).mockResolvedValue([watchLater]);
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    renderFeed();

    fireEvent.click(screen.getByText('Profile'));
    fireEvent.click(menuItem('Your videos'));
    fireEvent.click(within(await screen.findByRole('alert')).getByRole('button', { name: 'Try again' }));

    expect(await screen.findByRole('region', { name: 'Watch later' })).toBeTruthy();
    expect(fetchMyPlaylists).toHaveBeenCalledTimes(2);
  });

  it('sends the user to log in again if their session expired while loading playlists', async () => {
    vi.mocked(fetchMyPlaylists).mockRejectedValue(new ApiError(401, 'Not logged in.'));
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    renderFeed();
    await waitFor(() => expect(onLogout).toHaveBeenCalled());
  });

  it('shows Guest and a log in action in the profile menu for guests', () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    renderFeed(null);
    fireEvent.click(screen.getByText('Profile'));
    expect(screen.getByText('Guest')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Log in' })).toBeTruthy();
  });

  it('interests button goes to the interest picker', () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    renderFeed();
    fireEvent.click(menuItem('Interests'));
    expect(onEditInterests).toHaveBeenCalled();
  });

  it("adds a video to a signed-in user's watch history when play is pressed", async () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1), makeVideo(2)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed();
    scrollToBottom();
    await screen.findByText('Test video 2');

    expect(recordWatch).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'Play: Test video 2' }));
    expect(recordWatch).toHaveBeenCalledWith('video000002');
    expect(recordWatch).toHaveBeenCalledTimes(1);
  });

  it("keeps playing even if saving to the watch history fails", async () => {
    vi.mocked(recordWatch).mockRejectedValue(new Error('offline'));
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1)], nextPage: null, fetching: false });
    const { container, scrollToBottom } = renderFeed();
    scrollToBottom();
    await screen.findByText('Test video 1');

    fireEvent.click(screen.getByRole('button', { name: 'Play: Test video 1' }));
    await settle();
    expect(container.querySelector('iframe')).not.toBeNull();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it("doesn't keep a watch history for guests", async () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1)], nextPage: null, fetching: false });
    const { scrollToBottom } = renderFeed(null);
    scrollToBottom();
    await screen.findByText('Test video 1');

    fireEvent.click(screen.getByRole('button', { name: 'Play: Test video 1' }));
    expect(recordWatch).not.toHaveBeenCalled();
  });

  it("updates the sidebar's Today count after the watch history is cleared", async () => {
    vi.mocked(clearWatchHistory).mockResolvedValue(undefined);
    vi.mocked(fetchWatchHistory).mockResolvedValue({
      videos: [{ youtubeId: 'video000009', title: 'Watched earlier', creator: 'Test Channel', watchedAt: new Date().toISOString() }],
      limit: 25,
    });
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1)], nextPage: null, fetching: false });
    const { container, scrollToBottom } = renderFeed();
    scrollToBottom();
    await screen.findByText('Test video 1');
    const today = () => [...container.querySelectorAll('dt')].find((dt) => dt.textContent === 'Today')?.nextElementSibling?.textContent;
    await vi.waitFor(() => expect(today()).toBe('1'));

    fireEvent.click(screen.getByText('Profile'));
    fireEvent.click(menuItem('Watch history'));
    fireEvent.click(await screen.findByRole('button', { name: 'Clear history' }));
    fireEvent.click(screen.getByRole('button', { name: 'Yes, clear' }));
    await screen.findByText('Nothing here yet');
    fireEvent.click(screen.getByRole('button', { name: 'Back to feed' }));

    await screen.findByText('Test video 1');
    expect(today()).toBe('0');
  });

  it('opens the watch history from the menu, and a video from it back in the feed', async () => {
    const scrolledTo: Element[] = [];
    Element.prototype.scrollIntoView = function (this: Element) {
      scrolledTo.push(this);
    };
    vi.mocked(fetchWatchHistory).mockResolvedValue({
      videos: [{ youtubeId: 'video000009', title: 'Watched earlier', creator: 'Test Channel', watchedAt: '2026-10-21T12:00:00Z' }],
      limit: 25,
    });
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1)], nextPage: null, fetching: false });
    const { container, scrollToBottom } = renderFeed();
    scrollToBottom();
    await screen.findByText('Test video 1');

    fireEvent.click(screen.getByText('Profile'));
    fireEvent.click(menuItem('Watch history'));
    expect(await screen.findByRole('heading', { name: 'Watch history' })).toBeTruthy();
    fireEvent.click(await screen.findByRole('button', { name: 'Watched earlier' }));

    const first = container.querySelector('article')!;
    expect(first.id).toBe('video-video000009');
    expect(scrolledTo).toEqual([first]);
  });
});

describe('suggestSubjects', () => {
  const topics = [
    { id: 1, name: 'Math', parentId: null },
    { id: 2, name: 'Biology', parentId: null },
    { id: 3, name: 'History', parentId: null },
    { id: 4, name: 'Art', parentId: null },
    { id: 11, name: 'Algebra 2', parentId: 1 },
  ];

  it('only suggests whole subjects the feed is not built from yet', () => {
    expect(suggestSubjects(topics, [1], 0).map((topic) => topic.name)).toEqual(['Biology', 'History', 'Art']);
  });

  it('starts at a different subject depending on the seed, wrapping around', () => {
    expect(suggestSubjects(topics, [], 2, 3).map((topic) => topic.name)).toEqual(['History', 'Art', 'Math']);
    // the same seed always gives the same list
    expect(suggestSubjects(topics, [], 2, 3)).toEqual(suggestSubjects(topics, [], 2, 3));
  });

  it('suggests nothing when every subject is already picked', () => {
    expect(suggestSubjects(topics, [1, 2, 3, 4], 7)).toEqual([]);
  });

  it('opens the Study notebook straight from the Profile menu', async () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    vi.mocked(fetchSavedVideos).mockResolvedValue([{ ...makeVideo(92), title: 'Notebook lesson' }]);
    Element.prototype.scrollIntoView = vi.fn();
    renderFeed();
    fireEvent.click(screen.getByText('Profile'));
    fireEvent.click(menuItem('Study notebook'));
    expect(await screen.findByRole('heading', { name: 'Your videos' })).toBeTruthy();
    expect(await within(screen.getByRole('region', { name: 'Study notebook' })).findByRole('button', { name: 'Notebook lesson' })).toBeTruthy();
    await waitFor(() => expect(Element.prototype.scrollIntoView).toHaveBeenCalled());
  });
});

describe('FeedPage Flashcards cards', () => {
  const flashcard = (id: number) => ({
    id,
    front: `Term ${id}`,
    back: `Meaning ${id}.`,
    topicId: 1,
    topicName: 'Math',
    source: 'wikipedia' as const,
    sourceName: 'Wikipedia',
    license: 'CC BY-SA 4.0',
    licenseUrl: 'https://creativecommons.org/licenses/by-sa/4.0/',
    title: 'Mathematics',
    url: 'https://en.wikipedia.org/?curid=18831',
    saved: false,
  });

  it('asks for cards for the picked topics and puts them after the third video', async () => {
    vi.mocked(fetchFeedFlashcards).mockResolvedValue({ signedIn: false, cards: [1, 2, 3, 4].map(flashcard) });
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [1, 2, 3, 4, 5].map(makeVideo), nextPage: null, fetching: false });
    const { container, scrollToBottom } = renderFeed(null);
    await act(async () => { scrollToBottom(); });
    await screen.findByText('Test video 5');
    const [topicIds, , page] = vi.mocked(fetchFeedFlashcards).mock.calls[0];
    expect(topicIds).toEqual([1, 2]);
    expect(page).toBe(0);
    const cards = [...container.querySelectorAll('.feed-list > .video-card')];
    expect(cards).toHaveLength(6);
    expect(cards[3].classList.contains('flashcard-feed-card')).toBe(true);
    expect(within(cards[3] as HTMLElement).getByRole('button', { name: /Front: Term 1/ })).toBeTruthy();
    expect(within(cards[3] as HTMLElement).getByText('Log in to keep track of the cards you know.')).toBeTruthy();
  });

  it('leaves Flashcards cards out when none are ready', async () => {
    vi.mocked(fetchFeedFlashcards).mockResolvedValue({ signedIn: false, cards: [] });
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [1, 2, 3, 4, 5].map(makeVideo), nextPage: null, fetching: false });
    const { container, scrollToBottom } = renderFeed(null);
    await act(async () => { scrollToBottom(); });
    await screen.findByText('Test video 5');
    expect(container.querySelector('.flashcard-feed-card')).toBeNull();
  });
});

describe('FeedPage Review cards', () => {
  const due = {
    youtubeId: 'missed00001',
    videoTitle: 'Photosynthesis basics',
    creator: 'Test Channel',
    questionIndex: 0,
    question: 'What do plants use?',
    options: ['Sand', 'Sunlight', 'Salt', 'Rocks'],
    yourChoice: 2,
    missedAt: '2026-12-01T12:00:00Z',
    misses: 0,
  };
  const tenVideos = { videos: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10].map(makeVideo), nextPage: null, fetching: false };

  async function feedCards(user: typeof testUser | null) {
    const { container, scrollToBottom } = renderFeed(user);
    await act(async () => { scrollToBottom(); });
    await screen.findByText('Test video 10');
    await settle();
    return [...container.querySelectorAll('.feed-list > .video-card')];
  }

  it('puts a due missed question after the sixth video for signed-in users', async () => {
    vi.mocked(fetchDueQuestions).mockResolvedValue([due]);
    vi.mocked(fetchFeed).mockResolvedValue(tenVideos);
    const cards = await feedCards(testUser);
    expect(fetchDueQuestions).toHaveBeenCalledWith(1);
    const review = cards.findIndex((card) => card.classList.contains('review-feed-card'));
    expect(within(cards[review - 1] as HTMLElement).getByText('Test video 6')).toBeTruthy();
    expect(within(cards[review] as HTMLElement).getByText('What do plants use?')).toBeTruthy();
    expect(within(cards[review] as HTMLElement).getByText('Photosynthesis basics')).toBeTruthy();
  });

  it('answers through the same retry as the Review tab', async () => {
    vi.mocked(fetchDueQuestions).mockResolvedValue([due]);
    vi.mocked(retryMissedQuestion).mockResolvedValue({ correct: true, answerIndex: 1, explanation: 'Plants use sunlight.', cleared: true, dueAt: null });
    vi.mocked(fetchFeed).mockResolvedValue(tenVideos);
    await feedCards(testUser);
    fireEvent.click(screen.getByRole('button', { name: /Sunlight/ }));
    expect(await screen.findByText('Cleared.')).toBeTruthy();
    expect(retryMissedQuestion).toHaveBeenCalledWith('missed00001', 0, 1);
  });

  it('shows no Review card when nothing is due', async () => {
    vi.mocked(fetchFeed).mockResolvedValue(tenVideos);
    const cards = await feedCards(testUser);
    expect(fetchDueQuestions).toHaveBeenCalled();
    expect(cards).toHaveLength(10);
    expect(document.querySelector('.review-feed-card')).toBeNull();
  });

  it('never asks for guests', async () => {
    vi.mocked(fetchDueQuestions).mockResolvedValue([due]);
    vi.mocked(fetchFeed).mockResolvedValue(tenVideos);
    await feedCards(null);
    expect(fetchDueQuestions).not.toHaveBeenCalled();
    expect(document.querySelector('.review-feed-card')).toBeNull();
  });
});

describe('FeedPage Quick reads', () => {
  const reading: Reading = {
    id: 3,
    topicId: 28,
    topicName: 'Calculus',
    source: 'wikipedia',
    sourceName: 'Wikipedia',
    title: 'Calculus',
    extract: 'Calculus is the study of continuous change.',
    url: 'https://en.wikipedia.org/?curid=5176',
    license: 'CC BY-SA 4.0',
    licenseUrl: 'https://creativecommons.org/licenses/by-sa/4.0/',
  };

  it('asks for readings for the picked topics with the feed seed', async () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1)], nextPage: null, fetching: false });
    renderFeed();
    await settle();
    expect(fetchReadings).toHaveBeenCalledTimes(1);
    const [topicIds, seed] = vi.mocked(fetchReadings).mock.calls[0];
    expect(topicIds).toEqual([1, 2]);
    expect(Number.isInteger(seed)).toBe(true);
  });

  it('puts a Quick read after the fifth video', async () => {
    vi.mocked(fetchReadings).mockResolvedValue([reading]);
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [1, 2, 3, 4, 5, 6].map(makeVideo), nextPage: null, fetching: false });
    const { container, scrollToBottom } = renderFeed(null);
    await act(async () => { scrollToBottom(); });
    await screen.findByText('Test video 6');
    const cards = [...container.querySelectorAll('.feed-list > .video-card')];
    expect(cards).toHaveLength(7);
    expect(cards[5].classList.contains('reading-card')).toBe(true);
    expect(within(cards[5] as HTMLElement).getByText('Calculus is the study of continuous change.')).toBeTruthy();
  });

  // jsdom does no layout, so the list's height and the scroll calls are set up by hand
  function sizedList(container: HTMLElement) {
    const list = container.querySelector<HTMLElement>('#feed-list')!;
    Object.defineProperty(list, 'clientHeight', { value: 500, configurable: true });
    list.scrollTo = vi.fn() as unknown as typeof list.scrollTo;
    list.scrollBy = vi.fn() as unknown as typeof list.scrollBy;
    return list;
  }

  function lastUpNextProps() {
    return vi.mocked(UpNext).mock.lastCall![0];
  }

  it('keeps Up next counting videos while a Quick read is on screen', async () => {
    vi.mocked(fetchReadings).mockResolvedValue([reading]);
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [1, 2, 3, 4, 5, 6].map(makeVideo), nextPage: null, fetching: false });
    const { container, scrollToBottom } = renderFeed();
    await act(async () => { scrollToBottom(); });
    await screen.findByText('Test video 6');
    const list = sizedList(container);

    // the reading is card 5, after the fifth video (index 4)
    list.scrollTop = 2500;
    fireEvent.scroll(list);
    expect(lastUpNextProps().currentIndex).toBe(4);

    // picking the sixth video in Up next scrolls past the reading, to card 6
    act(() => lastUpNextProps().onSelect(5));
    expect(list.scrollTo).toHaveBeenCalledWith({ top: 3000, behavior: 'smooth' });
  });

  it('scrolls through a long Quick read with the keyboard before moving on', async () => {
    vi.mocked(fetchReadings).mockResolvedValue([reading]);
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [1, 2, 3, 4, 5, 6].map(makeVideo), nextPage: null, fetching: false });
    const { container, scrollToBottom } = renderFeed();
    await act(async () => { scrollToBottom(); });
    await screen.findByText('Test video 6');
    const list = sizedList(container);
    list.scrollTop = 2500;
    const text = container.querySelector<HTMLElement>('.reading-scroll')!;
    Object.defineProperty(text, 'clientHeight', { value: 300, configurable: true });
    Object.defineProperty(text, 'scrollHeight', { value: 700, configurable: true });
    text.scrollBy = vi.fn() as unknown as typeof text.scrollBy;

    fireEvent.keyDown(window, { key: 'ArrowDown' });
    expect(text.scrollBy).toHaveBeenCalledWith({ top: 240, behavior: 'smooth' });
    expect(list.scrollBy).not.toHaveBeenCalled();

    // at the end of the text, the next press moves to the next card
    text.scrollTop = 400;
    fireEvent.keyDown(window, { key: 'ArrowDown' });
    expect(list.scrollBy).toHaveBeenCalledWith({ top: 500, behavior: 'smooth' });
  });

  it("scrolls through a video's summary and quiz with the keyboard before moving on", async () => {
    vi.mocked(fetchReadings).mockResolvedValue([]);
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [1, 2, 3].map(makeVideo), nextPage: null, fetching: false });
    const { container, scrollToBottom } = renderFeed();
    await act(async () => { scrollToBottom(); });
    await screen.findByText('Test video 3');
    const list = sizedList(container);
    list.scrollTop = 500;
    // the second video's details scroll inside the card when the quiz doesn't fit under the video
    const panel = container.querySelectorAll<HTMLElement>('.video-panel-scroll')[1];
    Object.defineProperty(panel, 'clientHeight', { value: 200, configurable: true });
    Object.defineProperty(panel, 'scrollHeight', { value: 300, configurable: true });
    panel.scrollBy = vi.fn() as unknown as typeof panel.scrollBy;

    fireEvent.keyDown(window, { key: 'ArrowDown' });
    expect(panel.scrollBy).toHaveBeenCalledWith({ top: 100, behavior: 'smooth' });
    expect(list.scrollBy).not.toHaveBeenCalled();

    panel.scrollTop = 100;
    fireEvent.keyDown(window, { key: 'ArrowDown' });
    expect(list.scrollBy).toHaveBeenCalledWith({ top: 500, behavior: 'smooth' });
    // going back up scrolls the details back first
    fireEvent.keyDown(window, { key: 'ArrowUp' });
    expect(panel.scrollBy).toHaveBeenLastCalledWith({ top: -100, behavior: 'smooth' });
  });

  it("keeps the video on screen in place when readings arrive late", async () => {
    let finishReadings: (readings: Reading[]) => void = () => undefined;
    vi.mocked(fetchReadings).mockReturnValue(new Promise((resolve) => { finishReadings = resolve; }));
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [1, 2, 3, 4, 5, 6].map(makeVideo), nextPage: null, fetching: false });
    const { container, scrollToBottom } = renderFeed();
    await act(async () => { scrollToBottom(); });
    await screen.findByText('Test video 6');
    const list = sizedList(container);
    // watching the sixth video, before the reading has loaded
    list.scrollTop = 2500;
    fireEvent.scroll(list);

    await act(async () => { finishReadings([reading]); });
    // the reading went in before it, so the list scrolled one card down to keep it on screen
    expect(list.scrollTop).toBe(3000);
    expect(lastUpNextProps().currentIndex).toBe(5);
  });

  it('shows just videos, with no error, when readings fail to load', async () => {
    vi.mocked(fetchReadings).mockRejectedValue(new Error('Network down'));
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [1, 2, 3, 4, 5, 6].map(makeVideo), nextPage: null, fetching: false });
    const { container, scrollToBottom } = renderFeed();
    await act(async () => { scrollToBottom(); });
    await screen.findByText('Test video 6');
    expect(container.querySelector('.reading-card')).toBeNull();
    expect(screen.queryByText('Network down')).toBeNull();
  });
});

describe('FeedPage checkpoint cards', () => {
  const ready: MasteryOverview = {
    maxLevel: 5, summary: { topics: 1, atLevelTwo: 0, ready: 1, needsPractice: 0 }, openCheckpoint: null, placements: [],
    subjects: [{
      subjectId: 1, subject: 'Math', own: null, topicsAtLevelTwo: 0,
      topics: [{
        topicId: 25, topic: 'Algebra 2', parent: null, level: 1, nextLevel: 2, rightAnswers: 3, rightNeeded: 3,
        videos: 2, videosNeeded: 2, status: 'ready', hint: 'Ready.', retryAt: null, needsPractice: false, lastPracticed: null,
      }],
    }],
  };
  const tenVideos = Array.from({ length: 10 }, (_, i) => makeVideo(i + 1));

  it('puts a ready checkpoint after the ninth video for signed-in users', async () => {
    vi.mocked(fetchMastery).mockResolvedValue(ready);
    vi.mocked(fetchFeed).mockResolvedValue({ videos: tenVideos, nextPage: null, fetching: false });
    const { container, scrollToBottom } = renderFeed();
    await act(async () => { scrollToBottom(); });
    await screen.findByText('Test video 10');
    await waitFor(() => expect(container.querySelector('.checkpoint-feed-card')).not.toBeNull());
    const cards = [...container.querySelectorAll('.feed-list > .video-card')];
    expect(cards.indexOf(container.querySelector('.checkpoint-feed-card')!)).toBe(9);
    expect(within(cards[9] as HTMLElement).getByRole('heading', { name: 'Checkpoint ready: Algebra 2' })).toBeTruthy();
  });

  it('asks guests for nothing and shows no checkpoint card', async () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: tenVideos, nextPage: null, fetching: false });
    const { container, scrollToBottom } = renderFeed(null);
    await act(async () => { scrollToBottom(); });
    await screen.findByText('Test video 10');
    expect(fetchMastery).not.toHaveBeenCalled();
    expect(container.querySelector('.checkpoint-feed-card')).toBeNull();
  });

  it('opens Mastery from the Profile menu', async () => {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [], nextPage: null, fetching: false });
    renderFeed();
    fireEvent.click(screen.getByText('Profile'));
    fireEvent.click(menuItem('Mastery'));
    expect(await screen.findByRole('heading', { name: 'Your videos' })).toBeTruthy();
    expect(screen.getByRole('tab', { name: 'Mastery' }).getAttribute('aria-selected')).toBe('true');
    expect(await screen.findByText(/No levels yet/)).toBeTruthy();
  });
});

describe('FeedPage keyboard shortcuts', () => {
  // One video on screen; the list is given a height, since jsdom lays nothing out.
  async function showOneVideo(user: typeof testUser | null = testUser) {
    vi.mocked(fetchFeed).mockResolvedValue({ videos: [makeVideo(1), makeVideo(2)], nextPage: null, fetching: false });
    const rendered = renderFeed(user);
    await act(async () => { rendered.scrollToBottom(); });
    await screen.findByText('Test video 2');
    const list = rendered.container.querySelector<HTMLElement>('#feed-list')!;
    Object.defineProperty(list, 'clientHeight', { value: 500, configurable: true });
    list.scrollBy = vi.fn() as unknown as typeof list.scrollBy;
    return { ...rendered, list };
  }
  function press(key: string, options: Partial<KeyboardEventInit> = {}, target: Element | Document = document.body) {
    fireEvent.keyDown(target, { key, ...options });
  }
  function note() {
    return document.querySelector('.feed-shortcut-note')?.textContent ?? null;
  }

  it('L and D press the thumbs on the video in view, like clicking them', async () => {
    await showOneVideo();
    const like = screen.getAllByRole('button', { name: 'I liked this video' })[0];
    await act(async () => { press('l'); });
    await vi.waitFor(() => expect(saveMyVideoFeedback).toHaveBeenCalledWith('video000001', 'liked'));
    await waitFor(() => expect(like.getAttribute('aria-pressed')).toBe('true'));
    expect(note()).toBe('Liked.');
    await waitFor(() => expect((like as HTMLButtonElement).disabled).toBe(false));
    // pressing it again takes the like back, the same toggle as the button
    await act(async () => { press('L'); });
    await vi.waitFor(() => expect(saveMyVideoFeedback).toHaveBeenLastCalledWith('video000001', null));
    expect(note()).toBe('Took back your like.');
    await waitFor(() => expect((like as HTMLButtonElement).disabled).toBe(false));
    await act(async () => { press('d'); });
    await vi.waitFor(() => expect(saveMyVideoFeedback).toHaveBeenLastCalledWith('video000001', 'disliked'));
    // only the video in view was touched
    expect(saveMyVideoFeedback).not.toHaveBeenCalledWith('video000002', expect.anything());
  });

  it('S opens the save menu, and shortcuts stay off inside it', async () => {
    await showOneVideo();
    await act(async () => { press('s'); });
    const menu = await screen.findByRole('dialog', { name: 'Save video' });
    expect(menu.contains(document.activeElement)).toBe(true);
    press('l', {}, document.activeElement!);
    expect(saveMyVideoFeedback).not.toHaveBeenCalled();
  });

  it('S tells a guest to log in, like the sidebar does', async () => {
    await showOneVideo(null);
    await act(async () => { press('s'); });
    expect(note()).toBe('Log in to save videos.');
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('Q starts the summary and quiz for the video in view', async () => {
    // the summary request never answers here; only starting it matters
    vi.stubGlobal('fetch', vi.fn(() => new Promise(() => {})));
    try {
      const { container } = await showOneVideo();
      const firstCard = container.querySelectorAll('.feed-list > .video-card')[0];
      await act(async () => { press('q'); });
      expect(firstCard.querySelector('.study-start')).toBeNull();
      expect(within(firstCard as HTMLElement).getByText(/Writing a summary and quiz/)).toBeTruthy();
      // the second video's box wasn't started
      expect(container.querySelectorAll('.feed-list > .video-card')[1].querySelector('.study-start')).not.toBeNull();
      expect(note()).toBe('Writing a summary and quiz.');
    } finally {
      vi.unstubAllGlobals();
    }
  });

  it('? opens the shortcuts list, which keeps focus inside and closes with Escape', async () => {
    const { list } = await showOneVideo();
    const opener = screen.getByRole('button', { name: 'Keyboard shortcuts (?)' });
    opener.focus();
    await act(async () => { press('?', { shiftKey: true }, opener); });
    const dialog = screen.getByRole('dialog', { name: 'Keyboard shortcuts' });
    expect(dialog.getAttribute('aria-modal')).toBe('true');
    expect(dialog.contains(document.activeElement)).toBe(true);
    expect(within(dialog).getByText('Summarize and quiz me')).toBeTruthy();
    // the feed doesn't move or like anything while it's open
    press('j', {}, document.activeElement!);
    press('j');
    press('l');
    expect(list.scrollBy).not.toHaveBeenCalled();
    expect(saveMyVideoFeedback).not.toHaveBeenCalled();
    await act(async () => { press('Escape', {}, document.activeElement!); });
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(document.activeElement).toBe(opener);
  });

  it('the keyboard button beside the feed opens the same list', async () => {
    await showOneVideo(null);
    fireEvent.click(screen.getByRole('button', { name: 'Keyboard shortcuts (?)' }));
    expect(screen.getByRole('dialog', { name: 'Keyboard shortcuts' })).toBeTruthy();
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Close' }));
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('never fires while typing, or with Ctrl, Alt, Meta or Shift held', async () => {
    const { list } = await showOneVideo();
    const fields = [document.createElement('input'), document.createElement('textarea'), document.createElement('div')];
    fields[2].setAttribute('contenteditable', 'true');
    fields.forEach((field) => document.body.appendChild(field));
    for (const field of fields) {
      for (const key of ['l', 'd', 's', 'q', 'j', '?']) press(key, {}, field);
    }
    press('l', { ctrlKey: true });
    press('l', { altKey: true });
    press('l', { metaKey: true });
    press('L', { shiftKey: true });
    press('j', { metaKey: true });
    expect(saveMyVideoFeedback).not.toHaveBeenCalled();
    expect(list.scrollBy).not.toHaveBeenCalled();
    expect(screen.queryByRole('dialog')).toBeNull();
    fields.forEach((field) => field.remove());
  });
});

describe('FeedPage Quick check cards', () => {
  const check = (id: number): QuickCheck => ({
    id,
    question: `Question ${id}?`,
    options: ['Alpha', 'Beta', 'Gamma', 'Delta'],
    topicId: 1,
    topicName: 'Math',
    source: 'wikibooks',
    sourceName: 'Wikibooks',
    license: 'CC BY-SA 4.0',
    licenseUrl: 'https://creativecommons.org/licenses/by-sa/4.0/',
    title: 'Algebra',
    url: 'https://en.wikibooks.org/?curid=12',
  });
  const twentyVideos = { videos: Array.from({ length: 20 }, (_, i) => makeVideo(i + 1)), nextPage: null, fetching: false };

  beforeEach(() => {
    vi.mocked(fetchQuickChecks).mockReset().mockResolvedValue({ signedIn: false, checks: [] });
    vi.mocked(answerQuickCheck).mockReset();
  });
  afterEach(() => {
    vi.mocked(fetchQuickChecks).mockReset().mockResolvedValue({ signedIn: false, checks: [] });
  });

  async function feedCards(user: typeof testUser | null) {
    const { container, scrollToBottom } = renderFeed(user);
    await act(async () => { scrollToBottom(); });
    await screen.findByText('Test video 20');
    await settle();
    return [...container.querySelectorAll('.feed-list > .video-card')];
  }

  it('puts a question after the seventh video of every ten, for guests too', async () => {
    vi.mocked(fetchQuickChecks).mockResolvedValue({ signedIn: false, checks: [check(1), check(2)] });
    vi.mocked(fetchFeed).mockResolvedValue(twentyVideos);
    const cards = await feedCards(null);
    const [topicIds, seed] = vi.mocked(fetchQuickChecks).mock.calls[0];
    expect(topicIds).toEqual([1, 2]);
    expect(typeof seed).toBe('number');
    const spots = cards.flatMap((card, index) => (card.classList.contains('quick-check-feed-card') ? [index] : []));
    expect(spots).toHaveLength(2);
    expect(within(cards[spots[0] - 1] as HTMLElement).getByText('Test video 7')).toBeTruthy();
    expect(within(cards[spots[0]] as HTMLElement).getByText('Question 1?')).toBeTruthy();
    expect(within(cards[spots[1] - 1] as HTMLElement).getByText('Test video 17')).toBeTruthy();
    expect(within(cards[spots[1]] as HTMLElement).getByText('Question 2?')).toBeTruthy();
    // nothing else is next to it
    expect(cards[spots[0] + 1].querySelector('[data-shortcut="like"]')).not.toBeNull();
  });

  it('answers through the server and shows the explanation', async () => {
    vi.mocked(fetchQuickChecks).mockResolvedValue({ signedIn: true, checks: [check(1)] });
    vi.mocked(answerQuickCheck).mockResolvedValue({
      correct: true, answerIndex: 1, explanation: 'Beta is right.', signedIn: true, countsTowardGoal: true,
    });
    vi.mocked(fetchFeed).mockResolvedValue(twentyVideos);
    await feedCards(testUser);
    fireEvent.click(screen.getByRole('button', { name: /Beta/ }));
    expect(await screen.findByText('Beta is right.', { exact: false })).toBeTruthy();
    expect(answerQuickCheck).toHaveBeenCalledWith(1, 1);
  });

  it('skips the spot when no questions are ready or they fail to load', async () => {
    vi.mocked(fetchFeed).mockResolvedValue(twentyVideos);
    let cards = await feedCards(null);
    expect(cards).toHaveLength(20);
    cleanup();
    vi.mocked(fetchQuickChecks).mockRejectedValue(new ApiError(500, 'Server error'));
    cards = await feedCards(null);
    expect(cards).toHaveLength(20);
    expect(document.querySelector('.quick-check-feed-card')).toBeNull();
  });
});
