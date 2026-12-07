// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  allowPicture,
  approveAiTopic,
  banUser,
  banVideo,
  dismissQuizReports,
  downloadAuditLog,
  fetchAdminActions,
  fetchAdminStats,
  fetchAiTopics,
  fetchBannedVideos,
  fetchBlockedPictures,
  fetchReportedQuizzes,
  fetchSecurityLog,
  hidePicture,
  hideReading,
  refreshReading,
  removeAiTopic,
  rewriteQuiz,
  searchReadings,
  searchUsers,
  searchVideos,
  unbanUser,
  unbanVideo,
  unhideReading,
  TWO_STEP_REQUIRED,
  type AdminUser,
  type ReportedQuiz,
} from '../api/admin';
import { ApiError } from '../api/client';
import { fetchTopics } from '../api/feed';
import { fetchMfaStatus } from '../api/mfa';
import { MAX_ADMIN_REASON, MAX_ADMIN_SEARCH } from '../validation';
import AdminPage, { ADMIN_TAB_KEY } from './AdminPage';

// The real TWO_STEP_REQUIRED and isTwoStepRequired stay, so the page's check is the one tested.
vi.mock('../api/admin', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/admin')>()),
  fetchAdminStats: vi.fn(),
  searchUsers: vi.fn(),
  banUser: vi.fn(),
  unbanUser: vi.fn(),
  searchVideos: vi.fn(),
  fetchBannedVideos: vi.fn(),
  banVideo: vi.fn(),
  downloadAuditLog: vi.fn(),
  unbanVideo: vi.fn(),
  fetchAdminActions: vi.fn(),
  fetchAiTopics: vi.fn(),
  approveAiTopic: vi.fn(),
  removeAiTopic: vi.fn(),
  fetchSecurityLog: vi.fn(),
  fetchReportedQuizzes: vi.fn(),
  rewriteQuiz: vi.fn(),
  dismissQuizReports: vi.fn(),
  searchReadings: vi.fn(),
  refreshReading: vi.fn(),
  hideReading: vi.fn(),
  unhideReading: vi.fn(),
  fetchBlockedPictures: vi.fn(),
  hidePicture: vi.fn(),
  allowPicture: vi.fn(),
}));

vi.mock('../api/mfa', () => ({ fetchMfaStatus: vi.fn() }));
vi.mock('../api/feed', () => ({ fetchTopics: vi.fn() }));

function reportedQuiz(overrides: Partial<ReportedQuiz> = {}): ReportedQuiz {
  return {
    youtubeId: 'video000001',
    title: 'How Plants Grow',
    reports: 2,
    lastReportedAt: '2026-11-30T00:00:00Z',
    reasons: { wrongAnswer: 2, confusing: 0, notAboutVideo: 0, other: 0 },
    details: [],
    summary: 'Plants make food from light.',
    questions: [
      { question: 'What do plants use?', options: ['Sand', 'Sunlight', 'Salt', 'Rocks'], answerIndex: 1, explanation: 'Photosynthesis uses light.' },
    ],
    source: 'transcript',
    writtenAt: '2026-11-20T00:00:00Z',
    ...overrides,
  };
}

const adminUser = { id: 1, email: 'admin@sru.edu', username: 'testadmin', createdAt: '2026-10-05T00:00:00Z', admin: true };
const regularUser = { ...adminUser, id: 2, email: 'test@sru.edu', username: 'testuser', admin: false };

function userRow(overrides: Partial<AdminUser> = {}): AdminUser {
  return {
    id: 2,
    username: 'testuser',
    email: 'test@sru.edu',
    createdAt: '2026-10-05T00:00:00Z',
    admin: false,
    bannedAt: null,
    banReason: null,
    signupIp: '192.0.2.10',
    lastLoginIp: '198.51.100.7',
    lastLoginAt: '2026-10-20T12:00:00Z',
    ...overrides,
  };
}

const handlers = {
  onBack: vi.fn(),
  onEditInterests: vi.fn(),
  onShowLikedVideos: vi.fn(),
  onShowLeaderboard: vi.fn(),
  onShowAdmin: vi.fn(),
  onShowAccount: vi.fn(),
  onLogout: vi.fn(),
};

function renderPage(user: typeof adminUser | null = adminUser) {
  return render(<AdminPage user={user} {...handlers} />);
}

function usersTable() {
  return screen.getByRole('region', { name: 'Users' });
}

// The sections appear once the two-step check has answered, so wait for them.
function findSection(name: string) {
  return screen.findByRole('region', { name });
}

// Opens a tab of the admin tools and waits for its list to fill in (the "12 shown" line appears
// once the first load is done). Tab names can end in a count ("Topics, 2 need review"), so only
// the start has to match.
async function openTab(name: string) {
  fireEvent.click(await screen.findByRole('tab', { name: new RegExp(`^${name}`) }));
  await screen.findByText(/shown$|^Showing the/);
}

// The Videos tab with the banned videos showing.
async function openBannedVideos() {
  await openTab('Videos');
  fireEvent.click(screen.getByRole('button', { name: /^Banned \(/ }));
}

// The Activity tab with the security log showing.
async function openSecurityLog() {
  await openTab('Activity');
  fireEvent.click(screen.getByRole('button', { name: 'Security log' }));
}

// Every admin request the page can make when it opens.
const ADMIN_LOADS = [fetchAdminStats, searchUsers, searchVideos, fetchBannedVideos, fetchAdminActions, fetchAiTopics, fetchSecurityLog, fetchReportedQuizzes, searchReadings, fetchBlockedPictures];

beforeEach(() => {
  vi.clearAllMocks();
  sessionStorage.clear();
  vi.mocked(fetchTopics).mockResolvedValue([
    { id: 1, name: 'Math', parentId: null },
    { id: 25, name: 'Algebra 2', parentId: 1 },
    { id: 6, name: 'Space', parentId: null },
  ]);
  vi.mocked(fetchMfaStatus).mockResolvedValue({ enabled: true, recoveryCodesLeft: 10 });
  vi.mocked(fetchSecurityLog).mockResolvedValue([]);
  vi.mocked(fetchAdminStats).mockResolvedValue({ users: 3, bannedUsers: 0, admins: 1, videos: 12, bannedVideos: 1 });
  vi.mocked(searchUsers).mockResolvedValue([
    userRow({ id: 1, username: 'testadmin', email: 'admin@sru.edu', admin: true }),
    userRow(),
  ]);
  vi.mocked(searchVideos).mockResolvedValue([
    { youtubeId: 'video000001', title: 'How Plants Grow', channelTitle: 'Test Channel', topic: 'Biology' },
  ]);
  vi.mocked(fetchBannedVideos).mockResolvedValue([
    {
      youtubeId: 'video000009',
      title: 'Banned title',
      reason: 'Off-topic',
      bannedBy: 'testadmin',
      bannedAt: '2026-10-06T00:00:00Z',
    },
  ]);
  vi.mocked(fetchAdminActions).mockResolvedValue([
    {
      id: 1,
      admin: 'testadmin',
      action: 'ban_video',
      target: 'video000009',
      reason: 'Off-topic',
      ip: '203.0.113.5',
      createdAt: '2026-10-06T00:00:00Z',
    },
  ]);
  vi.mocked(banUser).mockResolvedValue(undefined);
  vi.mocked(unbanUser).mockResolvedValue(undefined);
  vi.mocked(banVideo).mockResolvedValue(undefined);
  vi.mocked(unbanVideo).mockResolvedValue(undefined);
  vi.mocked(fetchAiTopics).mockResolvedValue([
    { id: 121, name: 'Black Holes', subject: 'Space', addedBy: 'otheruser', createdAt: '2026-11-10T00:00:00Z', picks: 3, status: 'listed' },
    { id: 122, name: 'Cooking', subject: null, addedBy: null, createdAt: '2026-11-10T00:00:00Z', picks: 0, status: 'listed' },
  ]);
  vi.mocked(removeAiTopic).mockResolvedValue(undefined);
  vi.mocked(approveAiTopic).mockResolvedValue(undefined);
  vi.mocked(fetchReportedQuizzes).mockResolvedValue([]);
  vi.mocked(rewriteQuiz).mockResolvedValue(undefined);
  vi.mocked(dismissQuizReports).mockResolvedValue(undefined);
  vi.mocked(searchReadings).mockResolvedValue([
    {
      topicId: 6, topic: 'Space', subject: null, source: 'wikipedia', sourceName: 'Wikipedia', readingId: null, title: null, extract: null, url: null,
      fetchedAt: null, hidden: true, topicHidden: true, refreshRequested: false,
    },
    {
      topicId: 25, topic: 'Algebra 2', subject: 'Math', source: 'wikipedia', sourceName: 'Wikipedia', readingId: 2, title: 'Algebra', extract: 'Algebra is a branch of math.',
      url: 'https://en.wikipedia.org/?curid=2', fetchedAt: '2026-11-01T00:00:00Z', hidden: false, topicHidden: false, refreshRequested: false,
    },
    {
      topicId: 28, topic: 'Calculus', subject: 'Math', source: 'wikipedia', sourceName: 'Wikipedia', readingId: 3, title: 'Calculus', extract: 'Calculus studies change.',
      url: 'https://en.wikipedia.org/?curid=3', fetchedAt: '2026-11-01T00:00:00Z', hidden: false, topicHidden: false, refreshRequested: true,
    },
  ]);
  vi.mocked(refreshReading).mockResolvedValue(undefined);
  vi.mocked(hideReading).mockResolvedValue(undefined);
  vi.mocked(unhideReading).mockResolvedValue(undefined);
  vi.mocked(fetchBlockedPictures).mockResolvedValue([]);
  vi.mocked(hidePicture).mockResolvedValue(undefined);
  vi.mocked(allowPicture).mockResolvedValue(undefined);
});

afterEach(() => {
  cleanup();
});

describe('AdminPage', () => {
  it('turns away non-admins without asking the backend for anything', () => {
    renderPage(regularUser);
    expect(screen.getByRole('alert').textContent).toBe('You need admin access to use this page.');
    expect(fetchAdminStats).not.toHaveBeenCalled();
    expect(searchUsers).not.toHaveBeenCalled();
    expect(fetchMfaStatus).not.toHaveBeenCalled();
  });

  it('turns away guests too', () => {
    renderPage(null);
    expect(screen.getByRole('alert')).toBeTruthy();
    expect(fetchAdminStats).not.toHaveBeenCalled();
  });

  it('shows the overview, users, videos, banned videos and recent actions', async () => {
    renderPage();
    expect(await screen.findByText('testuser')).toBeTruthy();
    expect(screen.getByText('12')).toBeTruthy();
    await openTab('Videos');
    expect(await screen.findByText('How Plants Grow')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Banned (1)' }));
    expect(screen.getByText('Off-topic')).toBeTruthy();
    await openTab('Activity');
    const log = within(await findSection('Recent admin actions')).getByRole('table');
    expect(within(log).getByText('Banned video')).toBeTruthy();
    expect(within(log).getByText('Off-topic')).toBeTruthy();
  });

  describe('two-step verification', () => {
    it('asks for two-step verification first and loads nothing admin-only without it', async () => {
      vi.mocked(fetchMfaStatus).mockResolvedValue({ enabled: false, recoveryCodesLeft: 0 });
      renderPage();
      const card = await findSection('Turn on two-step verification');
      expect(within(card).getByText(/a password alone isn't enough/)).toBeTruthy();
      expect(screen.queryByRole('region', { name: 'Users' })).toBeNull();
      for (const load of ADMIN_LOADS) expect(load).not.toHaveBeenCalled();

      fireEvent.click(within(card).getByRole('button', { name: 'Go to Account' }));
      expect(handlers.onShowAccount).toHaveBeenCalledTimes(1);
    });

    it('shows Loading… while it checks', async () => {
      vi.mocked(fetchMfaStatus).mockReturnValue(new Promise(() => undefined));
      renderPage();
      expect((await screen.findByRole('status')).textContent).toBe('Loading…');
      expect(screen.queryByRole('region', { name: 'Users' })).toBeNull();
      expect(fetchAdminStats).not.toHaveBeenCalled();
    });

    it('loads the admin tools when it is on', async () => {
      renderPage();
      expect(await screen.findByText('testuser')).toBeTruthy();
      expect(screen.queryByRole('region', { name: 'Turn on two-step verification' })).toBeNull();
      for (const load of ADMIN_LOADS) expect(load).toHaveBeenCalledTimes(1);
    });

    it('sends the user to log in again when the check says the session is gone', async () => {
      vi.mocked(fetchMfaStatus).mockRejectedValue(new ApiError(401, 'Not logged in.'));
      renderPage();
      await vi.waitFor(() => expect(handlers.onLogout).toHaveBeenCalledTimes(1));
      expect(fetchAdminStats).not.toHaveBeenCalled();
    });

    it('shows the error with Try again, which checks again', async () => {
      vi.mocked(fetchMfaStatus)
        .mockRejectedValueOnce(new ApiError(503, 'The database is busy. Try again in a moment.'))
        .mockResolvedValue({ enabled: true, recoveryCodesLeft: 10 });
      renderPage();
      expect((await screen.findByRole('alert')).textContent).toContain('The database is busy.');
      expect(fetchAdminStats).not.toHaveBeenCalled();

      fireEvent.click(screen.getByRole('button', { name: 'Try again' }));
      expect(await screen.findByText('testuser')).toBeTruthy();
      expect(fetchMfaStatus).toHaveBeenCalledTimes(2);
      expect(screen.queryByRole('alert')).toBeNull();
    });

    it('shows the card when the backend says two-step got turned off', async () => {
      vi.mocked(fetchAdminStats).mockRejectedValue(new ApiError(403, TWO_STEP_REQUIRED));
      renderPage();
      expect(await findSection('Turn on two-step verification')).toBeTruthy();
      expect(screen.queryByRole('region', { name: 'Users' })).toBeNull();
      expect(screen.queryByRole('alert')).toBeNull();
    });

    it('shows the card when an action is refused because two-step got turned off', async () => {
      vi.mocked(banUser).mockRejectedValue(new ApiError(403, TWO_STEP_REQUIRED));
      renderPage();
      fireEvent.click(await screen.findByRole('button', { name: 'Ban testuser' }));
      fireEvent.change(screen.getByLabelText('Reason for banning testuser'), { target: { value: 'Spamming' } });
      fireEvent.click(screen.getByRole('button', { name: 'Confirm ban' }));
      expect(await findSection('Turn on two-step verification')).toBeTruthy();
      expect(screen.queryByRole('region', { name: 'Users' })).toBeNull();
    });
  });

  it('asks for a reason before banning a user', async () => {
    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: 'Ban testuser' }));

    const confirm = screen.getByRole<HTMLButtonElement>('button', { name: 'Confirm ban' });
    expect(confirm.disabled).toBe(true);
    expect(banUser).not.toHaveBeenCalled();

    fireEvent.change(screen.getByLabelText('Reason for banning testuser'), { target: { value: '  Spamming  ' } });
    fireEvent.click(confirm);

    await vi.waitFor(() => expect(banUser).toHaveBeenCalledWith(2, 'Spamming'));
    expect((await screen.findByRole('status')).textContent).toBe('Banned testuser.');
    // the lists are reloaded so the page shows the new state
    expect(fetchAdminActions).toHaveBeenCalledTimes(2);
  });

  it('keeps Confirm ban off for a reason that is only spaces, and caps reasons and searches at the backend limits', async () => {
    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: 'Ban testuser' }));
    const reason = screen.getByLabelText('Reason for banning testuser');
    fireEvent.change(reason, { target: { value: '     ' } });
    expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Confirm ban' }).disabled).toBe(true);
    expect(banUser).not.toHaveBeenCalled();

    expect(reason.getAttribute('maxlength')).toBe(String(MAX_ADMIN_REASON));
    expect(screen.getByLabelText('Search users').getAttribute('maxlength')).toBe(String(MAX_ADMIN_SEARCH));
    await openTab('Videos');
    expect(screen.getByLabelText('Reason for banning this link').getAttribute('maxlength')).toBe(String(MAX_ADMIN_REASON));
  });

  it('lets the admin back out of a ban', async () => {
    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: 'Ban testuser' }));
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));

    expect(screen.queryByRole('button', { name: 'Confirm ban' })).toBeNull();
    expect(banUser).not.toHaveBeenCalled();
  });

  it('never offers to ban admins, including yourself', async () => {
    renderPage();
    await screen.findByText('testuser');
    const adminRow = within(usersTable()).getByText('testadmin').closest('tr')!;
    expect(within(adminRow).queryByRole('button')).toBeNull();
    expect(within(adminRow).getByText('Admin')).toBeTruthy();
  });

  it('shows why a user was banned and can unban them', async () => {
    vi.mocked(searchUsers).mockResolvedValue([userRow({ bannedAt: '2026-10-06T00:00:00Z', banReason: 'Spamming' })]);
    renderPage();

    expect(await screen.findByText('Banned: Spamming')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Unban testuser' }));
    await vi.waitFor(() => expect(unbanUser).toHaveBeenCalledWith(2));
  });

  it('sends one unban for a double click', async () => {
    vi.mocked(searchUsers).mockResolvedValue([userRow({ bannedAt: '2026-10-06T00:00:00Z', banReason: 'Spamming' })]);
    vi.mocked(unbanUser).mockResolvedValue(undefined);
    renderPage();
    const unban = await screen.findByRole('button', { name: 'Unban testuser' });
    fireEvent.click(unban);
    fireEvent.click(unban);
    await screen.findByText('Unbanned testuser.');
    expect(unbanUser).toHaveBeenCalledTimes(1);
  });

  it('says the tables are loading until the first answers arrive', async () => {
    vi.mocked(searchUsers).mockReturnValue(new Promise(() => undefined));
    renderPage();
    expect(await within(await findSection('Users')).findByText('Loading…')).toBeTruthy();
    expect(within(usersTable()).queryByText('No users found.')).toBeNull();
  });

  it('searches users with what was typed', async () => {
    renderPage();
    await screen.findByText('testuser');
    fireEvent.change(screen.getByLabelText('Search users'), { target: { value: 'test' } });
    fireEvent.submit(screen.getByLabelText('Search users').closest('form')!);
    await vi.waitFor(() => expect(searchUsers).toHaveBeenLastCalledWith('test', 'all'));
  });

  it('keeps the newest user search when an older one answers last', async () => {
    renderPage();
    await screen.findByText('testuser');
    let finishSlowSearch: (rows: AdminUser[]) => void = () => {};
    vi.mocked(searchUsers)
      .mockReturnValueOnce(new Promise((resolve) => { finishSlowSearch = resolve; }))
      .mockResolvedValueOnce([userRow({ id: 3, username: 'newerresult' })]);
    const search = screen.getByLabelText('Search users');

    fireEvent.change(search, { target: { value: 'old' } });
    fireEvent.submit(search.closest('form')!);
    fireEvent.change(search, { target: { value: 'newer' } });
    fireEvent.submit(search.closest('form')!);
    expect(await within(usersTable()).findByText('newerresult')).toBeTruthy();

    finishSlowSearch([userRow({ id: 4, username: 'oldresult' })]);
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(within(usersTable()).queryByText('oldresult')).toBeNull();
    expect(within(usersTable()).getByText('newerresult')).toBeTruthy();
  });

  it('bans a video from the search results', async () => {
    renderPage();
    await openTab('Videos');
    fireEvent.click(await screen.findByRole('button', { name: 'Ban How Plants Grow' }));
    fireEvent.change(screen.getByLabelText('Reason for banning How Plants Grow'), { target: { value: 'Wrong topic' } });
    fireEvent.click(screen.getByRole('button', { name: 'Confirm ban' }));
    await vi.waitFor(() => expect(banVideo).toHaveBeenCalledWith('video000001', 'Wrong topic'));
  });

  it('bans a video from a pasted YouTube link', async () => {
    renderPage();
    await openTab('Videos');
    fireEvent.change(screen.getByLabelText('YouTube link or video id'), {
      target: { value: 'https://www.youtube.com/watch?v=dQw4w9WgXcQ' },
    });
    fireEvent.change(screen.getByLabelText('Reason for banning this link'), { target: { value: 'Not educational' } });
    fireEvent.click(screen.getByRole('button', { name: 'Ban video' }));
    await vi.waitFor(() => expect(banVideo).toHaveBeenCalledWith('dQw4w9WgXcQ', 'Not educational'));
  });

  it('turns Ban video off while the ban is being sent', async () => {
    let finish: () => void = () => {};
    vi.mocked(banVideo).mockReturnValue(new Promise<void>((resolve) => (finish = resolve)));
    renderPage();
    await openTab('Videos');
    fireEvent.change(screen.getByLabelText('YouTube link or video id'), { target: { value: 'dQw4w9WgXcQ' } });
    fireEvent.change(screen.getByLabelText('Reason for banning this link'), { target: { value: 'Not educational' } });
    const button = screen.getByRole<HTMLButtonElement>('button', { name: 'Ban video' });
    fireEvent.click(button);
    await vi.waitFor(() => expect(button.disabled).toBe(true));
    finish();
    await screen.findByText('Banned video dQw4w9WgXcQ.');
    expect(banVideo).toHaveBeenCalledTimes(1);
  });

  it("doesn't send a link that isn't a YouTube video", async () => {
    renderPage();
    await openTab('Videos');
    fireEvent.change(screen.getByLabelText('YouTube link or video id'), { target: { value: 'https://evil.example/x' } });
    fireEvent.change(screen.getByLabelText('Reason for banning this link'), { target: { value: 'x' } });
    fireEvent.click(screen.getByRole('button', { name: 'Ban video' }));

    expect((await screen.findByRole('alert')).textContent).toBe('That is not a YouTube video link or id.');
    expect(banVideo).not.toHaveBeenCalled();
  });

  it('unbans a video', async () => {
    renderPage();
    await openBannedVideos();
    fireEvent.click(await screen.findByRole('button', { name: 'Unban Banned title' }));
    await vi.waitFor(() => expect(unbanVideo).toHaveBeenCalledWith('video000009'));
  });

  it('shows YouTube titles and ban reasons as plain text', async () => {
    // titles come from YouTube and reasons are typed by people, so neither may become HTML
    vi.mocked(searchVideos).mockResolvedValue([
      { youtubeId: 'video000001', title: '<b>not bold</b>', channelTitle: 'Test Channel', topic: 'Biology' },
    ]);
    vi.mocked(searchUsers).mockResolvedValue([userRow({ bannedAt: '2026-10-06T00:00:00Z', banReason: '<i>x</i>' })]);
    const { container } = renderPage();

    expect(await screen.findByText('Banned: <i>x</i>')).toBeTruthy();
    expect(container.querySelector('i')).toBeNull();
    await openTab('Videos');
    expect(await screen.findByText('<b>not bold</b>')).toBeTruthy();
    expect(container.querySelector('b')).toBeNull();
  });

  it('shows a message if admin access was taken away', async () => {
    vi.mocked(fetchAdminStats).mockRejectedValue(new ApiError(403, 'Admins only.'));
    renderPage();
    expect((await screen.findByRole('alert')).textContent).toBe('You need admin access to use this page.');
  });

  it('offers Try again when a table fails to load, which loads every table again', async () => {
    vi.mocked(searchUsers).mockRejectedValueOnce(new ApiError(503, 'The database is busy. Try again in a moment.'));
    renderPage();
    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toContain('The database is busy.');

    fireEvent.click(within(alert).getByRole('button', { name: 'Try again' }));
    expect(await screen.findByText('testuser')).toBeTruthy();
    expect(searchUsers).toHaveBeenCalledTimes(2);
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('has no Try again when admin access was taken away', async () => {
    vi.mocked(fetchAdminStats).mockRejectedValue(new ApiError(403, 'Admins only.'));
    renderPage();
    await screen.findByRole('alert');
    expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull();
  });

  it('sends the user to log in again when their session has expired', async () => {
    vi.mocked(fetchAdminStats).mockRejectedValue(new ApiError(401, 'Not logged in.'));
    renderPage();
    await vi.waitFor(() => expect(handlers.onLogout).toHaveBeenCalledTimes(1));
  });

  it('shows the backend message when a ban fails', async () => {
    vi.mocked(banUser).mockRejectedValue(new ApiError(400, 'Admins can\'t be banned. Remove their admin access first.'));
    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: 'Ban testuser' }));
    fireEvent.change(screen.getByLabelText('Reason for banning testuser'), { target: { value: 'x' } });
    fireEvent.click(screen.getByRole('button', { name: 'Confirm ban' }));

    expect((await screen.findByRole('alert')).textContent).toBe(
      "Admins can't be banned. Remove their admin access first.",
    );
  });

  it('goes back to the feed', async () => {
    renderPage();
    await screen.findByText('testuser');
    fireEvent.click(screen.getByRole('button', { name: 'Back to feed' }));
    expect(handlers.onBack).toHaveBeenCalledTimes(1);
  });

  it('shows where each user signed up and last logged in from', async () => {
    renderPage();
    const row = (await within(await findSection('Users')).findByText('testuser')).closest('tr')!;
    expect(within(row).getByText('192.0.2.10')).toBeTruthy();
    expect(within(row).getByText('198.51.100.7')).toBeTruthy();
  });

  it('says when an older account has no recorded IPs', async () => {
    vi.mocked(searchUsers).mockResolvedValue([userRow({ signupIp: null, lastLoginIp: null, lastLoginAt: null })]);
    renderPage();
    const row = (await within(await findSection('Users')).findByText('testuser')).closest('tr')!;
    expect(within(row).getAllByText('Unknown IP')).toHaveLength(2);
    expect(within(row).getByText('Never')).toBeTruthy();
  });

  it('shows which IP each admin action came from', async () => {
    renderPage();
    await openTab('Activity');
    const actions = await screen.findByRole('region', { name: 'Recent admin actions' });
    expect(within(actions).getByRole('columnheader', { name: 'IP' })).toBeTruthy();
    expect(await within(actions).findByText('203.0.113.5')).toBeTruthy();
  });

  it('shows Unknown for admin actions from before IPs were recorded', async () => {
    vi.mocked(fetchAdminActions).mockResolvedValue([
      { id: 1, admin: 'testadmin', action: 'unban_user', target: 'testuser (#2)', reason: null, ip: null, createdAt: '2026-10-06T00:00:00Z' },
    ]);
    renderPage();
    await openTab('Activity');
    const actions = await screen.findByRole('region', { name: 'Recent admin actions' });
    expect(await within(actions).findByText('Unknown')).toBeTruthy();
  });

  it('can search users by IP address', async () => {
    renderPage();
    await screen.findByText('testuser');
    const search = screen.getByLabelText('Search users');
    expect(search.getAttribute('placeholder')).toContain('IP');
    fireEvent.change(search, { target: { value: '198.51.100.7' } });
    fireEvent.submit(search.closest('form')!);
    await vi.waitFor(() => expect(searchUsers).toHaveBeenLastCalledWith('198.51.100.7', 'all'));
  });

  it('lists AI-added topics with who added them and how many picked them', async () => {
    renderPage();
    await openTab('Topics');
    const section = await findSection('AI-added topics');
    expect(await within(section).findByText('Black Holes')).toBeTruthy();
    expect(within(section).getByText('otheruser')).toBeTruthy();
    expect(within(section).getByText('3')).toBeTruthy();
    // a subject has no subject of its own, and a deleted account shows as such
    expect(within(section).getByText('New subject')).toBeTruthy();
    expect(within(section).getByText('Deleted account')).toBeTruthy();
  });

  it('asks for a reason before removing an AI topic', async () => {
    renderPage();
    await openTab('Topics');
    const section = await findSection('AI-added topics');
    fireEvent.click(await within(section).findByRole('button', { name: 'Remove Black Holes' }));
    const confirm = within(section).getByRole('button', { name: 'Confirm removal' }) as HTMLButtonElement;
    expect(confirm.disabled).toBe(true);
    fireEvent.change(within(section).getByLabelText('Reason for removing Black Holes'), { target: { value: 'Not educational' } });
    fireEvent.click(confirm);
    expect(await screen.findByText('Removed "Black Holes".')).toBeTruthy();
    expect(removeAiTopic).toHaveBeenCalledWith(121, 'Not educational');
  });

  it('says who can see each AI topic and offers Approve only for hidden ones', async () => {
    vi.mocked(fetchAiTopics).mockResolvedValue([
      { id: 130, name: 'Origami', subject: 'Art', addedBy: 'testuser', createdAt: '2026-11-10T00:00:00Z', picks: 1, status: 'held' },
      { id: 131, name: 'Knitting', subject: 'Art', addedBy: 'testuser', createdAt: '2026-11-10T00:00:00Z', picks: 1, status: 'waiting' },
      { id: 121, name: 'Black Holes', subject: 'Space', addedBy: 'otheruser', createdAt: '2026-11-10T00:00:00Z', picks: 3, status: 'listed' },
    ]);
    renderPage();
    await openTab('Topics');
    const section = await findSection('AI-added topics');
    expect(await within(section).findByText('Followers only: held for you')).toBeTruthy();
    expect(within(section).getByText('Followers only: AI check not done yet')).toBeTruthy();
    expect(within(section).getByText('Everyone')).toBeTruthy();
    expect(within(section).getByRole('button', { name: 'Approve Origami' })).toBeTruthy();
    expect(within(section).getByRole('button', { name: 'Approve Knitting' })).toBeTruthy();
    expect(within(section).queryByRole('button', { name: 'Approve Black Holes' })).toBeNull();
  });

  it('approves a held topic and reloads the list', async () => {
    vi.mocked(fetchAiTopics).mockResolvedValue([
      { id: 130, name: 'Origami', subject: 'Art', addedBy: 'testuser', createdAt: '2026-11-10T00:00:00Z', picks: 1, status: 'held' },
    ]);
    renderPage();
    await openTab('Topics');
    const section = await findSection('AI-added topics');
    const approve = await within(section).findByRole('button', { name: 'Approve Origami' });
    vi.mocked(fetchAiTopics).mockClear();
    // a double click sends one request
    fireEvent.click(approve);
    fireEvent.click(approve);
    expect(await screen.findByText('Approved "Origami".')).toBeTruthy();
    expect(approveAiTopic).toHaveBeenCalledTimes(1);
    expect(approveAiTopic).toHaveBeenCalledWith(130);
    expect(fetchAiTopics).toHaveBeenCalled();
  });

  it('shows AI topic names as plain text', async () => {
    vi.mocked(fetchAiTopics).mockResolvedValue([
      { id: 5, name: '<b>bold</b>', subject: 'Space', addedBy: 'testuser', createdAt: '2026-11-10T00:00:00Z', picks: 0, status: 'held' },
    ]);
    const { container } = renderPage();
    await openTab('Topics');
    expect(await screen.findByText('<b>bold</b>')).toBeTruthy();
    expect(container.querySelector('b')).toBeNull();
  });

  it('downloads the full audit log as CSV and says so', async () => {
    vi.mocked(downloadAuditLog).mockResolvedValue(undefined);
    renderPage();
    await openTab('Activity');
    fireEvent.click(await screen.findByRole('button', { name: 'Download full log (CSV)' }));
    expect(await screen.findByText('Downloaded the audit log as a CSV file.')).toBeTruthy();
    expect(downloadAuditLog).toHaveBeenCalledOnce();
  });

  it('shows the error when the audit log download fails', async () => {
    vi.mocked(downloadAuditLog).mockRejectedValue(new ApiError(500, "Couldn't build the export file. Try again."));
    renderPage();
    await openTab('Activity');
    fireEvent.click(await screen.findByRole('button', { name: 'Download full log (CSV)' }));
    expect((await screen.findByRole('alert')).textContent).toContain("Couldn't build the export file");
    // the button works again so the admin can retry
    expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Download full log (CSV)' }).disabled).toBe(false);
  });

  describe('security log', () => {
    const failedLogin = {
      time: '2026-11-28T12:05:00Z', event: 'login', outcome: 'failure' as const,
      user: '-', ip: '192.0.2.1', detail: 'wrong password',
    };
    const signUp = {
      time: '2026-11-28T12:00:00Z', event: 'register', outcome: 'success' as const,
      user: '7', ip: '192.0.2.2', detail: '-',
    };

    function securityLog() {
      return screen.getByRole('region', { name: 'Security log' });
    }

    // The log's rows only, since the event filter's options repeat the event names.
    function logTable() {
      return within(securityLog()).getByRole('table');
    }

    it('lists events with friendly names and marks failures', async () => {
      vi.mocked(fetchSecurityLog).mockResolvedValue([failedLogin, signUp]);
      renderPage();
      await openSecurityLog();
      const section = await screen.findByRole('region', { name: 'Security log' });
      expect(await within(section).findByText('wrong password')).toBeTruthy();
      expect(within(logTable()).getByText('Log in')).toBeTruthy();
      expect(within(logTable()).getByText('Sign up')).toBeTruthy();
      expect(within(section).getByText('Failed')).toBeTruthy();
      expect(within(section).getByText('OK')).toBeTruthy();
      expect(within(section).getByText('192.0.2.1')).toBeTruthy();
      // "-" means no detail, so the cell stays empty instead of showing a dash
      const signUpRow = within(logTable()).getByText('Sign up').closest('tr')!;
      expect(signUpRow.lastElementChild!.textContent).toBe('');
    });

    it('shows event names it does not know as they are written', async () => {
      vi.mocked(fetchSecurityLog).mockResolvedValue([{ ...signUp, event: 'quiz_answer' }]);
      renderPage();
      await openSecurityLog();
      expect(await within(logTable()).findByText('quiz_answer')).toBeTruthy();
    });

    it('can show only failures', async () => {
      vi.mocked(fetchSecurityLog).mockResolvedValue([failedLogin, signUp]);
      renderPage();
      await openSecurityLog();
      await within(logTable()).findByText('Sign up');
      fireEvent.click(within(securityLog()).getByRole('checkbox', { name: 'Failures only' }));
      expect(within(logTable()).queryByText('Sign up')).toBeNull();
      expect(within(logTable()).getByText('Log in')).toBeTruthy();
    });

    it('says so when there are no failures', async () => {
      vi.mocked(fetchSecurityLog).mockResolvedValue([signUp]);
      renderPage();
      await openSecurityLog();
      await within(logTable()).findByText('Sign up');
      fireEvent.click(within(securityLog()).getByRole('checkbox', { name: 'Failures only' }));
      expect(within(securityLog()).getByText('No failures logged.')).toBeTruthy();
    });

    it('says when nothing has been logged yet', async () => {
      renderPage();
      await openSecurityLog();
      expect(await within(securityLog()).findByText('Nothing logged yet.')).toBeTruthy();
    });

    it('loads the newest events again on Refresh', async () => {
      renderPage();
      await openSecurityLog();
      const section = await screen.findByRole('region', { name: 'Security log' });
      await within(section).findByText('Nothing logged yet.');
      vi.mocked(fetchSecurityLog).mockResolvedValue([failedLogin]);
      fireEvent.click(within(section).getByRole('button', { name: 'Refresh' }));
      expect(await within(section).findByText('wrong password')).toBeTruthy();
      expect(fetchSecurityLog).toHaveBeenCalledTimes(2);
    });

    it('turns Refresh off while the log is loading, so it sends one request at a time', async () => {
      renderPage();
      await openSecurityLog();
      const section = await screen.findByRole('region', { name: 'Security log' });
      await within(section).findByText('Nothing logged yet.');
      let finish: (events: never[]) => void = () => {};
      vi.mocked(fetchSecurityLog).mockReturnValue(new Promise((resolve) => (finish = resolve)));
      fireEvent.click(within(section).getByRole('button', { name: 'Refresh' }));
      const busy = within(section).getByRole<HTMLButtonElement>('button', { name: 'Refreshing…' });
      expect(busy.disabled).toBe(true);
      finish([]);
      expect(await within(section).findByRole('button', { name: 'Refresh' })).toBeTruthy();
    });

    it('gives account and two-step events friendly names', async () => {
      vi.mocked(fetchSecurityLog).mockResolvedValue([
        { ...signUp, event: 'password_change' },
        { ...signUp, time: '2026-11-28T11:00:00Z', event: 'mfa_enabled' },
      ]);
      renderPage();
      await openSecurityLog();
      expect(await within(logTable()).findByText('Change password')).toBeTruthy();
      expect(within(logTable()).getByText('Two-step turned on')).toBeTruthy();
    });

    it('shows the error when Refresh fails', async () => {
      renderPage();
      await openSecurityLog();
      const section = await screen.findByRole('region', { name: 'Security log' });
      await within(section).findByText('Nothing logged yet.');
      vi.mocked(fetchSecurityLog).mockRejectedValue(new ApiError(500, 'Something went wrong on our end.'));
      fireEvent.click(within(section).getByRole('button', { name: 'Refresh' }));
      expect((await screen.findByRole('alert')).textContent).toContain('Something went wrong on our end.');
    });

    it('shows logged text as plain text, never as HTML', async () => {
      // details can come from users (e.g. a blocked request's Origin header)
      vi.mocked(fetchSecurityLog).mockResolvedValue([{ ...failedLogin, detail: '<img src=x onerror=alert(1)>' }]);
      const { container } = renderPage();
      await openSecurityLog();
      expect(await screen.findByText('<img src=x onerror=alert(1)>')).toBeTruthy();
      expect(container.querySelector('img[src="x"]')).toBeNull();
    });
  });

  describe('reported quizzes', () => {
    it('shows each reported quiz with its answer key and what reporters said, as plain text', async () => {
      vi.mocked(fetchReportedQuizzes).mockResolvedValue([reportedQuiz({ details: ['<b>It is sunlight</b>'] })]);
      const { container } = renderPage();
      await openTab('Reported quizzes');
      await openTab('Reported quizzes');
      const section = await screen.findByRole('article', { name: 'How Plants Grow' });
      expect(within(section).getByText(/2 reports/)).toBeTruthy();
      expect(within(section).getByText('Wrong answer: 2')).toBeTruthy();
      expect(within(section).queryByText(/Confusing/)).toBeNull();
      expect(within(section).getByText('<b>It is sunlight</b>')).toBeTruthy();
      expect(within(section).getByText('Plants make food from light.')).toBeTruthy();
      expect(within(section).getByText('Sunlight (answer)')).toBeTruthy();
      expect(within(section).getByText('Photosynthesis uses light.')).toBeTruthy();
      expect(within(section).getByText(/from the video's captions/)).toBeTruthy();
      expect(container.querySelector('b')).toBeNull();
    });

    it('says when nothing is reported', async () => {
      renderPage();
      await openTab('Reported quizzes');
      expect(await within(await findSection('Reported quizzes')).findByText('No reported quizzes.')).toBeTruthy();
    });

    it('asks for a reason, then rewrites the quiz', async () => {
      vi.mocked(fetchReportedQuizzes).mockResolvedValue([reportedQuiz()]);
      renderPage();
      await openTab('Reported quizzes');
      fireEvent.click(await screen.findByRole('button', { name: 'Rewrite the quiz for How Plants Grow' }));
      const confirm = screen.getByRole<HTMLButtonElement>('button', { name: 'Confirm rewrite' });
      expect(confirm.disabled).toBe(true);
      fireEvent.change(screen.getByLabelText('Reason for rewriting the quiz for How Plants Grow'), {
        target: { value: 'Answer key is wrong' },
      });
      fireEvent.click(confirm);
      await vi.waitFor(() => expect(rewriteQuiz).toHaveBeenCalledWith('video000001', 'Answer key is wrong'));
      expect((await screen.findByRole('status')).textContent).toBe('The quiz for "How Plants Grow" will be written again.');
      expect(fetchReportedQuizzes).toHaveBeenCalledTimes(2);
    });

    it('asks for a reason, then dismisses the reports', async () => {
      vi.mocked(fetchReportedQuizzes).mockResolvedValue([reportedQuiz()]);
      renderPage();
      await openTab('Reported quizzes');
      fireEvent.click(await screen.findByRole('button', { name: 'Dismiss the reports on How Plants Grow' }));
      fireEvent.change(screen.getByLabelText('Reason for dismissing the reports on How Plants Grow'), {
        target: { value: 'Checked, it is right' },
      });
      fireEvent.click(screen.getByRole('button', { name: 'Confirm dismiss' }));
      await vi.waitFor(() => expect(dismissQuizReports).toHaveBeenCalledWith('video000001', 'Checked, it is right'));
      expect(rewriteQuiz).not.toHaveBeenCalled();
    });
  });

  describe('Quick reads', () => {
    function readingsTable() {
      return screen.getByRole('region', { name: 'Quick reads' });
    }

    function findReadingsTable() {
      return findSection('Quick reads');
    }

    it('lists readings with their state', async () => {
      renderPage();
      await openTab('Quick reads');
      expect(await within(await findReadingsTable()).findByText('Algebra 2')).toBeTruthy();
      const link = within(readingsTable()).getByRole('link', { name: 'Algebra' });
      expect(link.getAttribute('href')).toBe('https://en.wikipedia.org/?curid=2');
      expect(link.getAttribute('rel')).toBe('noopener noreferrer');
      // the table only, since the status filter has buttons with the same words
      const rows = within(readingsTable()).getByRole('table');
      expect(within(rows).getByText('Hidden (whole topic)')).toBeTruthy();
      expect(within(rows).getAllByText('Wikipedia')).toHaveLength(3);
      expect(within(rows).getByText('Not looked up yet')).toBeTruthy();
      expect(within(rows).getByText('Refresh asked')).toBeTruthy();
    });

    it('searches by topic name', async () => {
      renderPage();
      await openTab('Quick reads');
      await within(await findReadingsTable()).findByText('Algebra 2');
      fireEvent.change(screen.getByLabelText('Search Quick reads'), { target: { value: 'alg' } });
      fireEvent.submit(screen.getByLabelText('Search Quick reads').closest('form')!);
      await vi.waitFor(() => expect(searchReadings).toHaveBeenLastCalledWith('alg', 'all', 'all'));
    });

    it('refreshes one, but not one already waiting or never looked up', async () => {
      renderPage();
      await openTab('Quick reads');
      const refresh = await screen.findByRole<HTMLButtonElement>('button', { name: 'Refresh the Quick read for Algebra 2 from Wikipedia' });
      expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Refresh the Quick read for Calculus from Wikipedia' }).disabled).toBe(true);
      expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Refresh the Quick read for Space from Wikipedia' }).disabled).toBe(true);
      fireEvent.click(refresh);
      await vi.waitFor(() => expect(refreshReading).toHaveBeenCalledWith(25, 'wikipedia'));
      expect((await screen.findByRole('status')).textContent).toBe(
        'The Wikipedia Quick read for Algebra 2 will be looked up again within about 10 minutes.',
      );
      expect(searchReadings).toHaveBeenCalledTimes(2);
    });

    it('asks for a reason before hiding one', async () => {
      renderPage();
      await openTab('Quick reads');
      fireEvent.click(await screen.findByRole('button', { name: 'Hide the Quick read for Algebra 2 from Wikipedia' }));
      fireEvent.change(screen.getByLabelText('Reason for hiding the Quick read for Algebra 2 from Wikipedia'), { target: { value: 'Vandalized' } });
      fireEvent.click(screen.getByRole('button', { name: 'Confirm hide' }));
      await vi.waitFor(() => expect(hideReading).toHaveBeenCalledWith(25, 'Vandalized', 'wikipedia'));
    });

    it('unhides a hidden one', async () => {
      renderPage();
      await openTab('Quick reads');
      // Space was hidden as a whole, so it's unhidden as a whole
      fireEvent.click(await screen.findByRole('button', { name: 'Unhide every Quick read for Space' }));
      await vi.waitFor(() => expect(unhideReading).toHaveBeenCalledWith(6));
      expect((await screen.findByRole('status')).textContent).toBe('The Quick reads for Space are shown again.');
    });

    it('unhides one source\'s reading on its own', async () => {
      vi.mocked(searchReadings).mockResolvedValue([
        {
          topicId: 25, topic: 'Algebra 2', subject: 'Math', source: 'arxiv', sourceName: 'arXiv', readingId: 9,
          title: 'Lecture notes on algebra', extract: 'An abstract.', url: 'https://arxiv.org/abs/1602.03006',
          fetchedAt: '2026-11-01T00:00:00Z', hidden: true, topicHidden: false, refreshRequested: false,
        },
      ]);
      renderPage();
      await openTab('Quick reads');
      expect(within(readingsTable()).getByRole('link', { name: 'Lecture notes on algebra' }).getAttribute('href'))
        .toBe('https://arxiv.org/abs/1602.03006');
      fireEvent.click(await screen.findByRole('button', { name: 'Unhide the Quick read for Algebra 2 from arXiv' }));
      await vi.waitFor(() => expect(unhideReading).toHaveBeenCalledWith(25, 'arxiv'));
      expect((await screen.findByRole('status')).textContent).toBe('The arXiv Quick read for Algebra 2 is shown again.');
    });

    it('can\'t hide a source\'s reading that was never stored', async () => {
      vi.mocked(searchReadings).mockResolvedValue([
        {
          topicId: 25, topic: 'Algebra 2', subject: 'Math', source: 'wikibooks', sourceName: 'Wikibooks', readingId: null,
          title: null, extract: null, url: null, fetchedAt: null, hidden: false, topicHidden: false, refreshRequested: false,
        },
      ]);
      renderPage();
      await openTab('Quick reads');
      const hide = await screen.findByRole<HTMLButtonElement>('button', { name: 'Hide the Quick read for Algebra 2 from Wikibooks' });
      expect(hide.disabled).toBe(true);
    });

    it('labels the new admin actions in the log', async () => {
      vi.mocked(fetchAdminActions).mockResolvedValue([
        { id: 2, admin: 'testadmin', action: 'hide_reading', target: 'Space (#6)', reason: 'Vandalized', ip: null, createdAt: '2026-11-30T00:00:00Z' },
        { id: 3, admin: 'testadmin', action: 'rewrite_quiz', target: 'video000001', reason: 'Wrong', ip: null, createdAt: '2026-11-30T00:00:00Z' },
        { id: 4, admin: 'testadmin', action: 'hide_picture', target: 'File:Leaf.jpg', reason: 'Vandalized', ip: null, createdAt: '2026-11-30T00:00:00Z' },
        { id: 5, admin: 'testadmin', action: 'allow_picture', target: 'File:Leaf.jpg', reason: null, ip: null, createdAt: '2026-11-30T00:00:00Z' },
      ]);
      renderPage();
      await openTab('Activity');
      // the table only, since the action type filter lists the same names
      const log = within(await findSection('Recent admin actions')).getByRole('table');
      expect(await within(log).findByText('Hid Quick read')).toBeTruthy();
      expect(within(log).getByText('Rewrote quiz')).toBeTruthy();
      expect(within(log).getByText('Hid picture')).toBeTruthy();
      expect(within(log).getByText('Allowed picture again')).toBeTruthy();
    });

    const picture = {
      url: 'https://upload.wikimedia.org/wikipedia/commons/1/11/Chloroplast-new.jpg',
      width: 748,
      height: 501,
      license: 'CC BY-SA 3.0',
      artist: '<b>Test Artist</b>',
      file: 'Chloroplast-new.jpg',
      filePage: 'https://commons.wikimedia.org/wiki/File:Chloroplast-new.jpg',
    };

    function readingWithPicture() {
      vi.mocked(searchReadings).mockResolvedValue([
        {
          topicId: 25, topic: 'Algebra 2', subject: 'Math', source: 'wikipedia', sourceName: 'Wikipedia', readingId: 2, title: 'Algebra',
          extract: 'Algebra is a branch of math.', url: 'https://en.wikipedia.org/?curid=2', fetchedAt: '2026-11-01T00:00:00Z',
          hidden: false, topicHidden: false, refreshRequested: false, image: picture,
        },
      ]);
    }

    it('shows a reading\'s picture with its credit, as plain text', async () => {
      readingWithPicture();
      renderPage();
      await openTab('Quick reads');
      const image = await within(await findReadingsTable()).findByRole('img', { name: 'Picture on Algebra 2 from Wikipedia' });
      expect(image.getAttribute('src')).toBe(picture.url);
      expect(image.getAttribute('referrerpolicy')).toBe('no-referrer');
      const table = within(readingsTable()).getByRole('table');
      expect(table.textContent).toContain('<b>Test Artist</b>');
      expect(table.querySelector('b')).toBeNull();
    });

    it('asks for a reason before hiding a picture', async () => {
      readingWithPicture();
      renderPage();
      await openTab('Quick reads');
      fireEvent.click(await screen.findByRole('button', { name: 'Hide the picture on Algebra 2 from Wikipedia' }));
      const confirm = screen.getByRole<HTMLButtonElement>('button', { name: 'Confirm hide' });
      expect(confirm.disabled).toBe(true);
      fireEvent.change(screen.getByLabelText('Reason for hiding the picture on Algebra 2 from Wikipedia'), { target: { value: 'Vandalized' } });
      fireEvent.click(confirm);
      await vi.waitFor(() => expect(hidePicture).toHaveBeenCalledWith(25, 'wikipedia', 'Vandalized'));
      expect((await screen.findByRole('status')).textContent).toBe(
        "Hid the picture on the Wikipedia Quick read for Algebra 2. Refreshes won't bring it back.",
      );
      // the hidden list is loaded again with everything else
      expect(fetchBlockedPictures).toHaveBeenCalledTimes(2);
    });

    it('offers no Hide picture on a reading without one', async () => {
      renderPage();
      await openTab('Quick reads');
      await screen.findByRole('button', { name: 'Hide the Quick read for Algebra 2 from Wikipedia' });
      expect(screen.queryByRole('button', { name: /Hide the picture on/ })).toBeNull();
    });

    it('lists hidden pictures and allows one again', async () => {
      vi.mocked(fetchBlockedPictures).mockResolvedValue([
        {
          id: 7, file: '<img src=x>.jpg', filePage: 'https://commons.wikimedia.org/wiki/File:%3Cimg_src%3Dx%3E.jpg', hiddenFrom: 'Math - Wikipedia',
          reason: 'Vandalized', blockedBy: null, blockedAt: '2026-12-01T00:00:00Z',
        },
      ]);
      renderPage();
      await openTab('Quick reads');
      fireEvent.click(await screen.findByRole('button', { name: 'Hidden pictures (1)' }));
      const table = within(readingsTable()).getByRole('table');
      expect(within(table).getByText('Math - Wikipedia')).toBeTruthy();
      expect(within(table).getByText('Deleted account')).toBeTruthy();
      // a file name from Commons is text, and the picture itself isn't loaded again
      expect(table.querySelector('img')).toBeNull();
      const link = within(table).getByRole('link', { name: /<img src=x>\.jpg/ });
      expect(link.getAttribute('href')).toBe('https://commons.wikimedia.org/wiki/File:%3Cimg_src%3Dx%3E.jpg');
      expect(link.getAttribute('rel')).toBe('noopener noreferrer');
      fireEvent.click(screen.getByRole('button', { name: 'Allow <img src=x>.jpg again' }));
      await vi.waitFor(() => expect(allowPicture).toHaveBeenCalledWith(7));
      expect((await screen.findByRole('status')).textContent).toBe(
        "<img src=x>.jpg is allowed again. Quick reads get it back the next time they're looked up.",
      );
    });
  });
});

describe('AdminPage tabs', () => {
  function tab(name: string) {
    return screen.getByRole('tab', { name: new RegExp(`^${name}`) });
  }

  it('opens on Users and shows only the open tab', async () => {
    renderPage();
    await screen.findByText('testuser');
    const tabs = within(screen.getByRole('tablist', { name: 'Admin tools' })).getAllByRole('tab');
    expect(tabs.map((t) => t.textContent)).toEqual(['Users', 'Videos', 'Topics', 'Reported quizzes', 'Quick reads', 'Flashcards', 'Quick checks', 'Activity']);
    expect(tab('Users').getAttribute('aria-selected')).toBe('true');
    expect(screen.getByRole('tabpanel', { name: 'Users' })).toBeTruthy();
    expect(screen.queryByRole('region', { name: 'Quick reads' })).toBeNull();

    await openTab('Quick reads');
    expect(tab('Quick reads').getAttribute('aria-selected')).toBe('true');
    expect(tab('Users').getAttribute('aria-selected')).toBe('false');
    expect(screen.queryByRole('region', { name: 'Users' })).toBeNull();
    expect(screen.getByRole('region', { name: 'Quick reads' })).toBeTruthy();
  });

  it('moves focus between tabs with the arrow keys, Home and End, without switching', async () => {
    renderPage();
    await screen.findByText('testuser');
    const list = screen.getByRole('tablist');
    // only the open tab is in the Tab order
    expect(tab('Users').tabIndex).toBe(0);
    expect(tab('Videos').tabIndex).toBe(-1);

    tab('Users').focus();
    fireEvent.keyDown(list, { key: 'ArrowRight' });
    expect(document.activeElement).toBe(tab('Videos'));
    fireEvent.keyDown(list, { key: 'End' });
    expect(document.activeElement).toBe(tab('Activity'));
    fireEvent.keyDown(list, { key: 'ArrowRight' });
    expect(document.activeElement).toBe(tab('Users'));
    fireEvent.keyDown(list, { key: 'ArrowLeft' });
    expect(document.activeElement).toBe(tab('Activity'));
    fireEvent.keyDown(list, { key: 'Home' });
    expect(document.activeElement).toBe(tab('Users'));
    expect(tab('Users').getAttribute('aria-selected')).toBe('true');
  });

  it('remembers the open tab for this browser tab', async () => {
    const first = renderPage();
    await openTab('Quick reads');
    expect(sessionStorage.getItem(ADMIN_TAB_KEY)).toBe('readings');
    first.unmount();

    renderPage();
    expect((await screen.findByRole('tab', { name: /^Quick reads/ })).getAttribute('aria-selected')).toBe('true');
    expect(await findSection('Quick reads')).toBeTruthy();
  });

  it('starts on Users when the remembered tab is not one it knows', async () => {
    sessionStorage.setItem(ADMIN_TAB_KEY, 'nonsense');
    renderPage();
    expect((await screen.findByRole('tab', { name: /^Users/ })).getAttribute('aria-selected')).toBe('true');
  });

  it('shows how many topics need review and quizzes are reported on their tabs', async () => {
    vi.mocked(fetchAiTopics).mockResolvedValue([
      { id: 130, name: 'Origami', subject: 'Art', addedBy: 'testuser', createdAt: '2026-11-10T00:00:00Z', picks: 1, status: 'held' },
      { id: 121, name: 'Black Holes', subject: 'Space', addedBy: 'otheruser', createdAt: '2026-11-10T00:00:00Z', picks: 3, status: 'listed' },
    ]);
    vi.mocked(fetchReportedQuizzes).mockResolvedValue([reportedQuiz(), reportedQuiz({ youtubeId: 'video000002', title: 'Rocks' })]);
    renderPage();
    expect(await screen.findByRole('tab', { name: 'Topics, 1 need review' })).toBeTruthy();
    expect(screen.getByRole('tab', { name: 'Reported quizzes, 2 reported' })).toBeTruthy();
  });

  it('shows no count on a tab with nothing waiting', async () => {
    renderPage();
    await screen.findByText('testuser');
    expect(tab('Topics').textContent).toBe('Topics');
    expect(tab('Reported quizzes').textContent).toBe('Reported quizzes');
  });
});

describe('AdminPage needs attention tiles', () => {
  function overview() {
    return screen.getByRole('region', { name: 'Overview' });
  }

  it('counts topics to review, reported quizzes and failed security events from what was loaded', async () => {
    vi.mocked(fetchAiTopics).mockResolvedValue([
      { id: 130, name: 'Origami', subject: 'Art', addedBy: 'testuser', createdAt: '2026-11-10T00:00:00Z', picks: 1, status: 'held' },
      { id: 131, name: 'Knitting', subject: 'Art', addedBy: 'testuser', createdAt: '2026-11-10T00:00:00Z', picks: 1, status: 'waiting' },
      { id: 121, name: 'Black Holes', subject: 'Space', addedBy: 'otheruser', createdAt: '2026-11-10T00:00:00Z', picks: 3, status: 'listed' },
    ]);
    vi.mocked(fetchReportedQuizzes).mockResolvedValue([reportedQuiz()]);
    vi.mocked(fetchSecurityLog).mockResolvedValue([
      { time: '2026-11-28T12:05:00Z', event: 'login', outcome: 'failure', user: '-', ip: '192.0.2.1', detail: 'wrong password' },
      { time: '2026-11-28T12:04:00Z', event: 'login', outcome: 'failure', user: '-', ip: '192.0.2.1', detail: 'wrong password' },
      { time: '2026-11-28T12:03:00Z', event: 'login', outcome: 'failure', user: '-', ip: '192.0.2.1', detail: 'wrong password' },
      { time: '2026-11-28T12:00:00Z', event: 'register', outcome: 'success', user: '7', ip: '192.0.2.2', detail: '-' },
    ]);
    renderPage();
    await screen.findByText('testuser');
    expect(within(overview()).getByRole('button', { name: /^Topics to review/ }).textContent).toMatch(/2$/);
    expect(within(overview()).getByRole('button', { name: /^Reported quizzes/ }).textContent).toMatch(/1$/);
    expect(within(overview()).getByRole('button', { name: /^Failed security events/ }).textContent).toMatch(/3$/);
  });

  it('shows dashes, not zeros, until the lists have loaded', async () => {
    vi.mocked(fetchAiTopics).mockReturnValue(new Promise(() => undefined));
    renderPage();
    const tile = await screen.findByRole('button', { name: /^Topics to review/ });
    expect(tile.textContent).toMatch(/–$/);
  });

  it('opens Topics filtered to the ones that need review', async () => {
    vi.mocked(fetchAiTopics).mockResolvedValue([
      { id: 130, name: 'Origami', subject: 'Art', addedBy: 'testuser', createdAt: '2026-11-10T00:00:00Z', picks: 1, status: 'held' },
      { id: 121, name: 'Black Holes', subject: 'Space', addedBy: 'otheruser', createdAt: '2026-11-10T00:00:00Z', picks: 3, status: 'listed' },
    ]);
    renderPage();
    await screen.findByText('testuser');
    fireEvent.click(within(overview()).getByRole('button', { name: /^Topics to review/ }));
    expect(screen.getByRole('tab', { name: /^Topics/ }).getAttribute('aria-selected')).toBe('true');
    const section = await findSection('AI-added topics');
    expect(within(section).getByRole('button', { name: /^Needs review/ }).getAttribute('aria-pressed')).toBe('true');
    expect(within(section).getByText('Origami')).toBeTruthy();
    expect(within(section).queryByText('Black Holes')).toBeNull();
  });

  it('opens Reported quizzes', async () => {
    vi.mocked(fetchReportedQuizzes).mockResolvedValue([reportedQuiz()]);
    renderPage();
    await screen.findByText('testuser');
    fireEvent.click(within(overview()).getByRole('button', { name: /^Reported quizzes/ }));
    expect(await screen.findByRole('article', { name: 'How Plants Grow' })).toBeTruthy();
  });

  it('opens the security log showing only failures', async () => {
    vi.mocked(fetchSecurityLog).mockResolvedValue([
      { time: '2026-11-28T12:05:00Z', event: 'login', outcome: 'failure', user: '-', ip: '192.0.2.1', detail: 'wrong password' },
      { time: '2026-11-28T12:00:00Z', event: 'register', outcome: 'success', user: '7', ip: '192.0.2.2', detail: '-' },
    ]);
    renderPage();
    await screen.findByText('testuser');
    fireEvent.click(within(overview()).getByRole('button', { name: /^Failed security events/ }));
    const section = await findSection('Security log');
    expect(within(section).getByRole<HTMLInputElement>('checkbox', { name: 'Failures only' }).checked).toBe(true);
    expect(within(section).getByText('wrong password')).toBeTruthy();
    expect(within(within(section).getByRole('table')).queryByText('Sign up')).toBeNull();
  });
});

describe('AdminPage filters', () => {
  it('asks the server for users by status', async () => {
    renderPage();
    await screen.findByText('testuser');
    const banned = screen.getByRole('button', { name: 'Banned' });
    fireEvent.click(banned);
    await vi.waitFor(() => expect(searchUsers).toHaveBeenLastCalledWith('', 'banned'));
    expect(banned.getAttribute('aria-pressed')).toBe('true');
    expect(screen.getByRole('button', { name: 'All' }).getAttribute('aria-pressed')).toBe('false');

    // a later search keeps the status
    fireEvent.change(screen.getByLabelText('Search users'), { target: { value: 'test' } });
    fireEvent.submit(screen.getByLabelText('Search users').closest('form')!);
    await vi.waitFor(() => expect(searchUsers).toHaveBeenLastCalledWith('test', 'banned'));
  });

  it('keeps the newest result when a status filter answers before an older search', async () => {
    renderPage();
    await screen.findByText('testuser');
    let finishSlow: (rows: AdminUser[]) => void = () => {};
    vi.mocked(searchUsers)
      .mockReturnValueOnce(new Promise((resolve) => { finishSlow = resolve; }))
      .mockResolvedValueOnce([userRow({ id: 3, username: 'bannedresult' })]);
    fireEvent.submit(screen.getByLabelText('Search users').closest('form')!);
    fireEvent.click(screen.getByRole('button', { name: 'Banned' }));
    expect(await screen.findByText('bannedresult')).toBeTruthy();
    finishSlow([userRow({ id: 4, username: 'oldresult' })]);
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(screen.queryByText('oldresult')).toBeNull();
  });

  it('lists subjects with their topics in the video topic filter and asks the server for one', async () => {
    renderPage();
    await openTab('Videos');
    const select = screen.getByLabelText<HTMLSelectElement>('Filter videos by topic');
    await vi.waitFor(() => expect(select.options).toHaveLength(4));
    expect([...select.options].map((o) => o.textContent)).toEqual(['All topics', 'Math', '   Algebra 2', 'Space']);

    fireEvent.change(select, { target: { value: '25' } });
    await vi.waitFor(() => expect(searchVideos).toHaveBeenLastCalledWith('', 25));
    fireEvent.change(select, { target: { value: '' } });
    await vi.waitFor(() => expect(searchVideos).toHaveBeenLastCalledWith('', null));
  });

  it('still works when the topic list fails to load', async () => {
    vi.mocked(fetchTopics).mockRejectedValue(new Error('offline'));
    renderPage();
    await openTab('Videos');
    expect(await screen.findByText('How Plants Grow')).toBeTruthy();
    await vi.waitFor(() => expect(screen.getByLabelText<HTMLSelectElement>('Filter videos by topic').disabled).toBe(true));
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('filters banned videos by title, id, reason or who banned them', async () => {
    vi.mocked(fetchBannedVideos).mockResolvedValue([
      { youtubeId: 'video000009', title: 'Banned title', reason: 'Off-topic', bannedBy: 'testadmin', bannedAt: '2026-10-06T00:00:00Z' },
      { youtubeId: 'video000010', title: null, reason: 'Spam', bannedBy: null, bannedAt: '2026-10-07T00:00:00Z' },
    ]);
    renderPage();
    await openBannedVideos();
    const filter = screen.getByLabelText('Filter banned videos');
    fireEvent.change(filter, { target: { value: 'spam' } });
    expect(screen.queryByText('Banned title')).toBeNull();
    expect(screen.getByText('video000010')).toBeTruthy();
    expect(screen.getByText('1 of 2 shown')).toBeTruthy();
    fireEvent.change(filter, { target: { value: 'video000009' } });
    expect(screen.getByText('Banned title')).toBeTruthy();
    fireEvent.change(filter, { target: { value: 'nothing like this' } });
    expect(screen.getByText('No banned videos match.')).toBeTruthy();
  });

  it('filters topics by status and name on the page', async () => {
    vi.mocked(fetchAiTopics).mockResolvedValue([
      { id: 130, name: 'Origami', subject: 'Art', addedBy: 'testuser', createdAt: '2026-11-10T00:00:00Z', picks: 1, status: 'held' },
      { id: 131, name: 'Knitting', subject: 'Art', addedBy: 'testuser', createdAt: '2026-11-10T00:00:00Z', picks: 1, status: 'waiting' },
      { id: 121, name: 'Black Holes', subject: 'Space', addedBy: 'otheruser', createdAt: '2026-11-10T00:00:00Z', picks: 3, status: 'listed' },
    ]);
    renderPage();
    await openTab('Topics');
    const section = await findSection('AI-added topics');
    const chip = (name: RegExp) => within(section).getByRole('button', { name });

    fireEvent.click(chip(/^Held/));
    expect(within(section).getByText('Origami')).toBeTruthy();
    expect(within(section).queryByText('Knitting')).toBeNull();
    fireEvent.click(chip(/^Waiting/));
    expect(within(section).getByText('Knitting')).toBeTruthy();
    expect(within(section).queryByText('Origami')).toBeNull();
    fireEvent.click(chip(/^Listed/));
    expect(within(section).getByText('Black Holes')).toBeTruthy();
    fireEvent.click(chip(/^Needs review/));
    expect(within(section).getByText('Origami')).toBeTruthy();
    expect(within(section).getByText('Knitting')).toBeTruthy();
    expect(within(section).queryByText('Black Holes')).toBeNull();

    fireEvent.change(within(section).getByLabelText('Filter topics by name'), { target: { value: 'orig' } });
    expect(within(section).queryByText('Knitting')).toBeNull();
    expect(within(section).getByText('1 of 3 shown')).toBeTruthy();
    fireEvent.change(within(section).getByLabelText('Filter topics by name'), { target: { value: 'zzz' } });
    expect(within(section).getByText('No topics match these filters.')).toBeTruthy();
    // nothing was asked of the server for any of it
    expect(fetchAiTopics).toHaveBeenCalledTimes(1);
  });

  it('filters reported quizzes by reason and sorts them by newest report', async () => {
    vi.mocked(fetchReportedQuizzes).mockResolvedValue([
      reportedQuiz({ youtubeId: 'video000001', title: 'How Plants Grow', reports: 3, lastReportedAt: '2026-11-20T00:00:00Z' }),
      reportedQuiz({
        youtubeId: 'video000002', title: 'Rocks', reports: 1, lastReportedAt: '2026-11-30T00:00:00Z',
        reasons: { wrongAnswer: 0, confusing: 1, notAboutVideo: 0, other: 0 },
      }),
    ]);
    renderPage();
    await openTab('Reported quizzes');
    const titles = () => screen.getAllByRole('article').map((a) => a.getAttribute('aria-label'));
    expect(titles()).toEqual(['How Plants Grow', 'Rocks']);

    fireEvent.change(screen.getByLabelText('Sort reported quizzes'), { target: { value: 'newest' } });
    expect(titles()).toEqual(['Rocks', 'How Plants Grow']);

    const reasons = screen.getByRole('group', { name: 'Report reason' });
    fireEvent.click(within(reasons).getByRole('button', { name: 'Confusing' }));
    expect(titles()).toEqual(['Rocks']);
    expect(screen.getByText('1 of 2 shown')).toBeTruthy();
    fireEvent.click(within(reasons).getByRole('button', { name: 'Not about the video' }));
    expect(screen.queryAllByRole('article')).toHaveLength(0);
    expect(screen.getByText('No reported quizzes for this reason.')).toBeTruthy();
  });

  it('asks the server for Quick reads by status', async () => {
    renderPage();
    await openTab('Quick reads');
    const filters = screen.getByRole('group', { name: 'Show Quick reads' });
    for (const [label, status] of [['Hidden', 'hidden'], ['Refresh asked', 'refresh'], ['Nothing found yet', 'missing'], ['Shown', 'shown']]) {
      fireEvent.click(within(filters).getByRole('button', { name: label }));
      await vi.waitFor(() => expect(searchReadings).toHaveBeenLastCalledWith('', status, 'all'));
    }
  });

  it('asks the server for Quick reads by source', async () => {
    renderPage();
    await openTab('Quick reads');
    const sources = screen.getByRole('group', { name: 'Quick read source' });
    for (const [label, source] of [['arXiv', 'arxiv'], ['Wikibooks', 'wikibooks'], ['Wikiversity', 'wikiversity'], ['All sources', 'all']]) {
      fireEvent.click(within(sources).getByRole('button', { name: label }));
      await vi.waitFor(() => expect(searchReadings).toHaveBeenLastCalledWith('', 'all', source));
    }
  });

  it('asks the server for admin actions by type and text', async () => {
    renderPage();
    await openTab('Activity');
    fireEvent.change(screen.getByLabelText('Filter admin actions by type'), { target: { value: 'hide_reading' } });
    await vi.waitFor(() => expect(fetchAdminActions).toHaveBeenLastCalledWith({ action: 'hide_reading', search: '' }));

    fireEvent.change(screen.getByLabelText('Search admin actions'), { target: { value: 'vandal' } });
    fireEvent.submit(screen.getByLabelText('Search admin actions').closest('form')!);
    await vi.waitFor(() => expect(fetchAdminActions).toHaveBeenLastCalledWith({ action: 'hide_reading', search: 'vandal' }));
  });

  it('filters the security log by event and by user, IP or details', async () => {
    vi.mocked(fetchSecurityLog).mockResolvedValue([
      { time: '2026-11-28T12:05:00Z', event: 'login', outcome: 'failure', user: '-', ip: '192.0.2.1', detail: 'wrong password' },
      { time: '2026-11-28T12:00:00Z', event: 'register', outcome: 'success', user: '7', ip: '192.0.2.2', detail: '-' },
      { time: '2026-11-28T11:00:00Z', event: 'password_change', outcome: 'success', user: '7', ip: '198.51.100.7', detail: '-' },
    ]);
    renderPage();
    await openSecurityLog();
    const section = await findSection('Security log');
    const table = () => within(section).getByRole('table');
    const events = within(section).getByLabelText<HTMLSelectElement>('Filter security log by event');
    // only the kinds in the log, by their friendly names
    expect([...events.options].map((o) => o.textContent)).toEqual(['All events', 'Change password', 'Log in', 'Sign up']);

    fireEvent.change(events, { target: { value: 'register' } });
    expect(within(table()).getByText('Sign up')).toBeTruthy();
    expect(within(table()).queryByText('Log in')).toBeNull();
    fireEvent.change(events, { target: { value: 'all' } });

    const text = within(section).getByLabelText('Filter security log');
    fireEvent.change(text, { target: { value: '198.51' } });
    expect(within(table()).getByText('Change password')).toBeTruthy();
    expect(within(table()).queryByText('Sign up')).toBeNull();
    fireEvent.change(text, { target: { value: 'WRONG' } });
    expect(within(table()).getByText('Log in')).toBeTruthy();
    expect(within(section).getByText('1 of 3 shown')).toBeTruthy();
    fireEvent.change(text, { target: { value: 'nobody' } });
    expect(within(section).getByText('No events match these filters.')).toBeTruthy();
  });
});

describe('AdminPage result counts', () => {
  it('says how many rows a search found', async () => {
    renderPage();
    await screen.findByText('testuser');
    expect(screen.getByText('2 shown')).toBeTruthy();
  });

  it('says when a search came back full, since there may be more', async () => {
    vi.mocked(searchUsers).mockResolvedValue(
      Array.from({ length: 50 }, (_, i) => userRow({ id: 100 + i, username: i === 0 ? 'testuser' : `testuser${i}` })),
    );
    renderPage();
    await screen.findByText('testuser');
    expect(screen.getByText('Showing the newest 50. Narrow the search to see others.')).toBeTruthy();
  });

  it('says "first" for Quick reads, which come back by name', async () => {
    vi.mocked(searchReadings).mockResolvedValue(
      Array.from({ length: 50 }, (_, i) => ({
        topicId: i + 1, topic: `Topic ${i}`, subject: null, source: 'wikipedia' as const, sourceName: 'Wikipedia', readingId: null,
        title: null, extract: null, url: null, fetchedAt: null, hidden: false, topicHidden: false, refreshRequested: false,
      })),
    );
    renderPage();
    await openTab('Quick reads');
    expect(screen.getByText('Showing the first 50. Narrow the search to see others.')).toBeTruthy();
  });
});
