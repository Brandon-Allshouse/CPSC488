import { type FormEvent, type ReactNode, useEffect, useRef, useState } from 'react';
import {
  Ban,
  BookOpen,
  CircleAlert,
  CircleCheck,
  Download,
  Film,
  Flag,
  History,
  Loader2,
  ShieldCheck,
  Sparkles,
  ShieldOff,
  UserX,
  Users,
} from 'lucide-react';
import {
  approveAiTopic,
  banUser,
  banVideo,
  dismissQuizReports,
  downloadAuditLog,
  fetchAdminActions,
  fetchAdminStats,
  fetchAiTopics,
  fetchBannedVideos,
  fetchReportedQuizzes,
  fetchSecurityLog,
  hideReading,
  isTwoStepRequired,
  refreshReading,
  removeAiTopic,
  rewriteQuiz,
  searchReadings,
  searchUsers,
  searchVideos,
  unbanUser,
  unbanVideo,
  unhideReading,
  type AdminAction,
  type AdminReading,
  type AdminStats,
  type AdminUser,
  type AdminVideo,
  type AiTopic,
  type BannedVideo,
  type ReportedQuiz,
  type SecurityEvent,
} from '../api/admin';
import { ApiError, HttpStatus, isSessionExpired } from '../api/client';
import { fetchMfaStatus } from '../api/mfa';
import { MAX_ADMIN_REASON, parseYoutubeId } from '../validation';
import { AdminSection, BanReasonForm, DateAndIp, EmptyRow, SearchForm, TwoStepRequired } from '@/components/admin/AdminParts';
import { ACTION_LABELS, formatDate, MILD_ACTIONS, TOPIC_STATUS_LABELS } from '@/components/admin/adminLabels';
import ReportedQuizCard from '@/components/admin/ReportedQuizCard';
import SecurityLogSection from '@/components/admin/SecurityLogSection';
import PageLayout, { type PageNavigation } from '@/components/layout/PageLayout';
import { Alert } from '@/components/ui/alert';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table';

// The page's state and requests live here; the pieces it's drawn with are in components/admin.
// Only reachable from the profile menu when user.admin is true. Hiding the menu item is just
// convenience: every request here is checked again by the backend, which answers 403 to non-admins.
export default function AdminPage(navigation: PageNavigation) {
  const { user, onLogout } = navigation;
  const [stats, setStats] = useState<AdminStats | null>(null);
  const [userSearch, setUserSearch] = useState('');
  const [users, setUsers] = useState<AdminUser[]>([]);
  const [videoSearch, setVideoSearch] = useState('');
  const [videos, setVideos] = useState<AdminVideo[]>([]);
  const [bannedVideos, setBannedVideos] = useState<BannedVideo[]>([]);
  const [actions, setActions] = useState<AdminAction[]>([]);
  const [aiTopics, setAiTopics] = useState<AiTopic[]>([]);
  const [reportedQuizzes, setReportedQuizzes] = useState<ReportedQuiz[]>([]);
  const [readingSearch, setReadingSearch] = useState('');
  const [readings, setReadings] = useState<AdminReading[]>([]);
  const [securityEvents, setSecurityEvents] = useState<SecurityEvent[]>([]);
  // Which row's "Ban" button was pressed, e.g. "user:5" or "video:dQw4w9WgXcQ".
  const [pendingBan, setPendingBan] = useState<string | null>(null);
  const [videoLink, setVideoLink] = useState('');
  const [videoLinkReason, setVideoLinkReason] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [downloading, setDownloading] = useState(false);
  const [reloadingLog, setReloadingLog] = useState(false);
  const userSearchRun = useRef(0);
  const videoSearchRun = useRef(0);
  const readingSearchRun = useRef(0);
  const [loaded, setLoaded] = useState(false);
  // A table failed on the first load, so its "nothing found" row can't be trusted: the error
  // gets a "Try again" that loads every table again.
  const [loadFailed, setLoadFailed] = useState(false);
  const [acting, setActing] = useState(false);
  const actingRef = useRef(false);
  // The backend refuses every admin request until two-step verification is on, so the page checks
  // that first and shows what to do instead of a wall of errors. 'failed': the check itself failed.
  const [twoStep, setTwoStep] = useState<'checking' | 'on' | 'off' | 'failed'>('checking');
  // Bumped by "Try again" after a failed check, which runs the check again.
  const [checkTries, setCheckTries] = useState(0);

  // 401: the session is gone, so back to login. 403: two-step got turned off (say, in another tab)
  // or not an admin (anymore). Anything else: its message.
  function handleError(err: unknown) {
    if (isTwoStepRequired(err)) {
      setTwoStep('off');
    } else if (isSessionExpired(err)) {
      onLogout();
    } else if (err instanceof ApiError && err.status === HttpStatus.Forbidden) {
      setError('You need admin access to use this page.');
    } else {
      setError(err instanceof Error ? err.message : 'Something went wrong.');
    }
  }

  // The parts of the page every ban or unban changes.
  async function refreshSummary() {
    const [newStats, newBanned, newActions, newTopics, newEvents, newReports] = await Promise.all([
      fetchAdminStats(),
      fetchBannedVideos(),
      fetchAdminActions(),
      fetchAiTopics(),
      fetchSecurityLog(),
      fetchReportedQuizzes(),
    ]);
    setStats(newStats);
    setBannedVideos(newBanned);
    setActions(newActions);
    setAiTopics(newTopics);
    setSecurityEvents(newEvents);
    setReportedQuizzes(newReports);
  }

  // The security log's Refresh button: loads the newest events again.
  async function reloadSecurityLog() {
    setError(null);
    setReloadingLog(true);
    try {
      setSecurityEvents(await fetchSecurityLog());
    } catch (err) {
      handleError(err);
    } finally {
      setReloadingLog(false);
    }
  }

  // Checks two-step verification, then loads every table at once. Nothing admin-only is asked for
  // while two-step is off. One table failing shows an error but doesn't stop the others filling in.
  // `cancelled` drops the answer if the page is gone or the check was started again.
  useEffect(() => {
    if (!user?.admin) return;
    let cancelled = false;
    setTwoStep('checking');
    setError(null);
    setLoaded(false);
    setLoadFailed(false);
    fetchMfaStatus().then(
      (status) => {
        if (cancelled) return;
        if (!status.enabled) {
          setTwoStep('off');
          return;
        }
        setTwoStep('on');
        void Promise.allSettled([refreshSummary(), reloadUsers(), reloadVideos(), reloadReadings()]).then((results) => {
          if (cancelled) return;
          const failed = results.find((result) => result.status === 'rejected');
          if (failed) {
            handleError(failed.reason);
            // Trying again won't help a lost session or lost admin access.
            const refused = isSessionExpired(failed.reason) || (failed.reason instanceof ApiError && failed.reason.status === HttpStatus.Forbidden);
            if (!refused) setLoadFailed(true);
          }
          setLoaded(true);
        });
      },
      (err: unknown) => {
        if (cancelled) return;
        if (isSessionExpired(err)) {
          onLogout();
          return;
        }
        setError(err instanceof Error ? err.message : "Couldn't check your two-step verification.");
        setTwoStep('failed');
      },
    );
    return () => {
      cancelled = true;
    };
    // Runs when the page opens and on "Try again"; the user doesn't change while it's open.
  }, [user, checkTries]);

  // Until the first load is done, an empty table means "still loading", not "nothing there".
  const shown = (empty: string) => (loaded ? empty : 'Loading…');

  // Runs a ban or unban, then reloads what it changed. Shows the outcome either way. One at a
  // time: the ref catches a double click that lands before the buttons re-render disabled.
  async function runAction(action: () => Promise<void>, done: string, reload: () => Promise<void>) {
    if (actingRef.current) return;
    actingRef.current = true;
    setActing(true);
    setError(null);
    setNotice(null);
    try {
      await action();
      setPendingBan(null);
      setNotice(done);
      await Promise.all([refreshSummary(), reload()]);
    } catch (err) {
      handleError(err);
    } finally {
      actingRef.current = false;
      setActing(false);
    }
  }

  // Downloads the full admin log as CSV (the table only shows the newest entries).
  async function exportAuditLog() {
    setError(null);
    setNotice(null);
    setDownloading(true);
    try {
      await downloadAuditLog();
      setNotice('Downloaded the audit log as a CSV file.');
    } catch (err) {
      handleError(err);
    } finally {
      setDownloading(false);
    }
  }

  // Only the newest search may fill a table, so a slow earlier one can't replace newer results.
  const reloadUsers = () => {
    const run = ++userSearchRun.current;
    return searchUsers(userSearch).then((found) => {
      if (run === userSearchRun.current) setUsers(found);
    });
  };
  // Same as reloadUsers, for the videos table.
  const reloadVideos = () => {
    const run = ++videoSearchRun.current;
    return searchVideos(videoSearch).then((found) => {
      if (run === videoSearchRun.current) setVideos(found);
    });
  };

  // Same as reloadUsers, for the Quick reads table.
  const reloadReadings = () => {
    const run = ++readingSearchRun.current;
    return searchReadings(readingSearch).then((found) => {
      if (run === readingSearchRun.current) setReadings(found);
    });
  };

  // The search forms run their search and show any error at the top of the page.
  function submitReadingSearch(e: FormEvent) {
    e.preventDefault();
    setError(null);
    reloadReadings().catch(handleError);
  }

  function submitUserSearch(e: FormEvent) {
    e.preventDefault();
    setError(null);
    reloadUsers().catch(handleError);
  }

  function submitVideoSearch(e: FormEvent) {
    e.preventDefault();
    setError(null);
    reloadVideos().catch(handleError);
  }

  // Bans a video from a pasted link or id, which works even for videos not in the feed yet.
  async function submitVideoLink(e: FormEvent) {
    e.preventDefault();
    const youtubeId = parseYoutubeId(videoLink);
    if (!youtubeId) {
      setError('That is not a YouTube video link or id.');
      return;
    }
    await runAction(() => banVideo(youtubeId, videoLinkReason.trim()), `Banned video ${youtubeId}.`, async () => {
      setVideoLink('');
      setVideoLinkReason('');
      await reloadVideos();
    });
  }

  if (!user?.admin) {
    return (
      <PageLayout {...navigation} name="admin" title="Admin">
        <Alert variant="destructive" role="alert">
          <ShieldOff aria-hidden="true" />
          You need admin access to use this page.
        </Alert>
      </PageLayout>
    );
  }

  if (twoStep !== 'on') {
    return (
      <PageLayout {...navigation} name="admin" title="Admin">
        {twoStep === 'checking' && (
          <p role="status" className="flex items-center justify-center gap-2 py-12 text-sm text-muted-foreground">
            <Loader2 aria-hidden="true" className="size-4 animate-spin" />
            Loading…
          </p>
        )}
        {twoStep === 'failed' && (
          <Alert variant="destructive" role="alert">
            <CircleAlert aria-hidden="true" />
            <span>{error}</span>
            <Button type="button" variant="outline" size="sm" onClick={() => setCheckTries((n) => n + 1)}>
              Try again
            </Button>
          </Alert>
        )}
        {twoStep === 'off' && <TwoStepRequired onShowAccount={navigation.onShowAccount} />}
      </PageLayout>
    );
  }

  const statTiles: [string, number | undefined, ReactNode][] = [
    ['Users', stats?.users, <Users key="users" />],
    ['Banned users', stats?.bannedUsers, <UserX key="banned-users" />],
    ['Admins', stats?.admins, <ShieldCheck key="admins" />],
    ['Videos', stats?.videos, <Film key="videos" />],
    ['Banned videos', stats?.bannedVideos, <Ban key="banned-videos" />],
  ];

  return (
    <PageLayout {...navigation} name="admin" title="Admin" description="Ban users and videos, fix reported quizzes and Quick reads, and see what other admins did.">
      {error && (
        <Alert variant="destructive" role="alert">
          <CircleAlert aria-hidden="true" />
          <span>{error}</span>
          {loadFailed && (
            <Button type="button" variant="outline" size="sm" onClick={() => setCheckTries((n) => n + 1)}>
              Try again
            </Button>
          )}
        </Alert>
      )}
      {notice && (
        <Alert variant="success" role="status" className="admin-notice">
          <CircleCheck aria-hidden="true" />
          {notice}
        </Alert>
      )}

      <AdminSection id="admin-overview" title="Overview" icon={<ShieldCheck />}>
        <dl className="admin-stats grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-5">
          {statTiles.map(([label, value, icon]) => (
            <div key={label} className="rounded-lg border bg-background/50 p-4 transition-colors duration-150 hover:border-primary/50">
              <dt className="flex items-center gap-1.5 text-xs text-muted-foreground [&_svg]:size-3.5">
                {icon}
                {label}
              </dt>
              <dd className="mt-1 text-2xl font-semibold tabular-nums">{value ?? '–'}</dd>
            </div>
          ))}
        </dl>
      </AdminSection>

      <AdminSection
        id="admin-users"
        title="Users"
        icon={<Users />}
        description="Banning logs the user out everywhere and blocks their login. Search by IP to find other accounts from the same place."
      >
        <SearchForm
          label="Search users"
          placeholder="Username, email or IP address"
          value={userSearch}
          onChange={setUserSearch}
          onSubmit={submitUserSearch}
        />
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead scope="col">Username</TableHead>
              <TableHead scope="col">Email</TableHead>
              <TableHead scope="col">Joined</TableHead>
              <TableHead scope="col">Last login</TableHead>
              <TableHead scope="col">Status</TableHead>
              <TableHead scope="col" className="text-right">Action</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {users.length === 0 && <EmptyRow columns={6}>{shown('No users found.')}</EmptyRow>}
            {users.map((row) => (
              <TableRow key={row.id}>
                <TableCell className="font-medium">{row.username}</TableCell>
                <TableCell className="text-muted-foreground">{row.email}</TableCell>
                <TableCell>
                  <DateAndIp date={row.createdAt} ip={row.signupIp} />
                </TableCell>
                <TableCell>
                  <DateAndIp date={row.lastLoginAt} ip={row.lastLoginIp} />
                </TableCell>
                <TableCell>
                  {row.admin ? (
                    <Badge>Admin</Badge>
                  ) : row.bannedAt ? (
                    <Badge variant="destructive">{`Banned: ${row.banReason}`}</Badge>
                  ) : (
                    <Badge variant="success">Active</Badge>
                  )}
                </TableCell>
                <TableCell className="text-right">
                  {row.admin || row.id === user.id ? null : row.bannedAt ? (
                    <Button
                      size="sm"
                      variant="outline"
                      aria-label={`Unban ${row.username}`}
                      disabled={acting}
                      onClick={() => runAction(() => unbanUser(row.id), `Unbanned ${row.username}.`, reloadUsers)}
                    >
                      Unban
                    </Button>
                  ) : pendingBan === `user:${row.id}` ? (
                    <BanReasonForm
                      label={row.username}
                      onCancel={() => setPendingBan(null)}
                      onConfirm={(reason) => runAction(() => banUser(row.id, reason), `Banned ${row.username}.`, reloadUsers)}
                    />
                  ) : (
                    <Button
                      size="sm"
                      variant="destructive-outline"
                      aria-label={`Ban ${row.username}`}
                      onClick={() => setPendingBan(`user:${row.id}`)}
                    >
                      Ban
                    </Button>
                  )}
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </AdminSection>

      <AdminSection
        id="admin-videos"
        title="Videos"
        icon={<Film />}
        description="Banned videos leave the feed and everyone's liked lists, and are never fetched again."
      >
        <form className="admin-search flex flex-col gap-2 rounded-lg border border-dashed p-3 sm:flex-row" onSubmit={submitVideoLink}>
          <Input
            aria-label="YouTube link or video id"
            placeholder="YouTube link or video id"
            className="sm:flex-[2]"
            value={videoLink}
            onChange={(e) => setVideoLink(e.target.value)}
          />
          <Input
            aria-label="Reason for banning this link"
            placeholder="Reason"
            className="sm:flex-1"
            value={videoLinkReason}
            maxLength={MAX_ADMIN_REASON}
            onChange={(e) => setVideoLinkReason(e.target.value)}
          />
          <Button type="submit" variant="destructive" disabled={acting || videoLink.trim() === '' || videoLinkReason.trim() === ''}>
            <Ban aria-hidden="true" />
            Ban video
          </Button>
        </form>
        <p className="admin-hint -mt-2 text-xs text-muted-foreground">Works for any YouTube video, even ones not in the feed yet.</p>
        <SearchForm
          label="Search videos"
          placeholder="Title, channel or id"
          value={videoSearch}
          onChange={setVideoSearch}
          onSubmit={submitVideoSearch}
        />
        {/* Up to 50 results, so this list scrolls on its own instead of making the page huge. */}
        <div className="max-h-[28rem] overflow-y-auto rounded-md border">
          <Table>
            <TableHeader className="sticky top-0 z-10 bg-card">
              <TableRow>
                <TableHead scope="col">Title</TableHead>
                <TableHead scope="col">Channel</TableHead>
                <TableHead scope="col">Topic</TableHead>
                <TableHead scope="col" className="text-right">Action</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {videos.length === 0 && <EmptyRow columns={4}>{shown('No videos found.')}</EmptyRow>}
              {videos.map((video) => (
                <TableRow key={video.youtubeId}>
                  <TableCell className="max-w-80 truncate font-medium" title={video.title}>
                    {video.title}
                  </TableCell>
                  <TableCell className="text-muted-foreground">{video.channelTitle}</TableCell>
                  <TableCell>
                    <Badge variant="outline">{video.topic}</Badge>
                  </TableCell>
                  <TableCell className="text-right">
                    {pendingBan === `video:${video.youtubeId}` ? (
                      <BanReasonForm
                        label={video.title}
                        onCancel={() => setPendingBan(null)}
                        onConfirm={(reason) =>
                          runAction(() => banVideo(video.youtubeId, reason), `Banned "${video.title}".`, reloadVideos)
                        }
                      />
                    ) : (
                      <Button
                        size="sm"
                        variant="destructive-outline"
                        aria-label={`Ban ${video.title}`}
                        onClick={() => setPendingBan(`video:${video.youtubeId}`)}
                      >
                        Ban
                      </Button>
                    )}
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </div>
      </AdminSection>

      <AdminSection
        id="admin-banned-videos"
        title="Banned videos"
        icon={<Ban />}
        description="An unbanned video comes back the next time its topic is refreshed."
      >
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead scope="col">Video</TableHead>
              <TableHead scope="col">Reason</TableHead>
              <TableHead scope="col">Banned by</TableHead>
              <TableHead scope="col">Date</TableHead>
              <TableHead scope="col" className="text-right">Action</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {bannedVideos.length === 0 && <EmptyRow columns={5}>{shown('No banned videos.')}</EmptyRow>}
            {bannedVideos.map((video) => (
              <TableRow key={video.youtubeId}>
                <TableCell className="max-w-72 truncate font-medium">{video.title ?? video.youtubeId}</TableCell>
                <TableCell>{video.reason}</TableCell>
                <TableCell className="text-muted-foreground">{video.bannedBy ?? 'Deleted account'}</TableCell>
                <TableCell className="text-muted-foreground">{formatDate(video.bannedAt)}</TableCell>
                <TableCell className="text-right">
                  <Button
                    size="sm"
                    variant="outline"
                    aria-label={`Unban ${video.title ?? video.youtubeId}`}
                    disabled={acting}
                    onClick={() =>
                      runAction(() => unbanVideo(video.youtubeId), `Unbanned ${video.title ?? video.youtubeId}.`, reloadVideos)
                    }
                  >
                    Unban
                  </Button>
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </AdminSection>

      <AdminSection
        id="admin-ai-topics"
        title="AI-added topics"
        icon={<Sparkles />}
        description="Topics users added with the AI topic finder. Only the people who follow a new topic see it until the AI review passes it. Ones the review couldn't clear are held here, first in the list, until you approve or remove them. Removing one also removes its videos and blocks the name, so it can't be added again."
      >
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead scope="col">Topic</TableHead>
              <TableHead scope="col">Subject</TableHead>
              <TableHead scope="col">Added by</TableHead>
              <TableHead scope="col">Date</TableHead>
              <TableHead scope="col">Picked by</TableHead>
              <TableHead scope="col">Seen by</TableHead>
              <TableHead scope="col" className="text-right">Action</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {aiTopics.length === 0 && <EmptyRow columns={7}>{shown('No AI-added topics yet.')}</EmptyRow>}
            {aiTopics.map((topic) => (
              <TableRow key={topic.id}>
                <TableCell className="font-medium">{topic.name}</TableCell>
                <TableCell className="text-muted-foreground">{topic.subject ?? 'New subject'}</TableCell>
                <TableCell className="text-muted-foreground">{topic.addedBy ?? 'Deleted account'}</TableCell>
                <TableCell className="text-muted-foreground">{formatDate(topic.createdAt)}</TableCell>
                <TableCell className="tabular-nums">{topic.picks}</TableCell>
                <TableCell className="text-muted-foreground">{TOPIC_STATUS_LABELS[topic.status]}</TableCell>
                <TableCell className="text-right">
                  {pendingBan === `topic:${topic.id}` ? (
                    <BanReasonForm
                      verb="remove"
                      label={topic.name}
                      onCancel={() => setPendingBan(null)}
                      onConfirm={(reason) =>
                        runAction(() => removeAiTopic(topic.id, reason), `Removed "${topic.name}".`, async () => {})
                      }
                    />
                  ) : (
                    <div className="flex justify-end gap-2">
                      {topic.status !== 'listed' && (
                        <Button
                          size="sm"
                          variant="outline"
                          aria-label={`Approve ${topic.name}`}
                          disabled={acting}
                          onClick={() => runAction(() => approveAiTopic(topic.id), `Approved "${topic.name}".`, async () => {})}
                        >
                          Approve
                        </Button>
                      )}
                      <Button
                        size="sm"
                        variant="destructive-outline"
                        aria-label={`Remove ${topic.name}`}
                        onClick={() => setPendingBan(`topic:${topic.id}`)}
                      >
                        Remove
                      </Button>
                    </div>
                  )}
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </AdminSection>

      <AdminSection
        id="admin-quiz-reports"
        title="Reported quizzes"
        icon={<Flag />}
        description="Summaries and quizzes users said are wrong, most reported first. Rewrite deletes it so the AI writes a new one the next time the video is opened; points already earned stay. Dismiss keeps it and clears the reports."
      >
        {reportedQuizzes.length === 0 && <p className="py-4 text-center text-sm text-muted-foreground">{shown('No reported quizzes.')}</p>}
        {reportedQuizzes.map((quiz) => (
          <ReportedQuizCard
            key={quiz.youtubeId}
            quiz={quiz}
            pending={pendingBan === `rewrite:${quiz.youtubeId}` ? 'rewrite' : pendingBan === `dismiss:${quiz.youtubeId}` ? 'dismiss' : null}
            onAsk={(kind) => setPendingBan(`${kind}:${quiz.youtubeId}`)}
            onCancel={() => setPendingBan(null)}
            onRewrite={(reason) =>
              runAction(() => rewriteQuiz(quiz.youtubeId, reason), `The quiz for "${quiz.title}" will be written again.`, async () => {})
            }
            onDismiss={(reason) =>
              runAction(() => dismissQuizReports(quiz.youtubeId, reason), `Dismissed the reports on "${quiz.title}".`, async () => {})
            }
          />
        ))}
      </AdminSection>

      <AdminSection
        id="admin-readings"
        title="Quick reads"
        icon={<BookOpen />}
        description="Wikipedia openings shown in the feed. Refresh has it looked up again within about 10 minutes. Hide stops showing it, even after refreshes, until you unhide it."
      >
        <SearchForm
          label="Search Quick reads"
          placeholder="Topic name"
          value={readingSearch}
          onChange={setReadingSearch}
          onSubmit={submitReadingSearch}
        />
        <div className="max-h-[28rem] overflow-y-auto rounded-md border">
          <Table>
            <TableHeader className="sticky top-0 z-10 bg-card">
              <TableRow>
                <TableHead scope="col">Topic</TableHead>
                <TableHead scope="col">Article</TableHead>
                <TableHead scope="col">Updated</TableHead>
                <TableHead scope="col">Status</TableHead>
                <TableHead scope="col" className="text-right">Action</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {readings.length === 0 && <EmptyRow columns={5}>{shown('No Quick reads found.')}</EmptyRow>}
              {/* Wikipedia text: plain text only. The link is built by the backend from a page id. */}
              {readings.map((reading) => (
                <TableRow key={reading.topicId}>
                  <TableCell>
                    <div className="font-medium">{reading.topic}</div>
                    {reading.subject && <div className="text-xs text-muted-foreground">{reading.subject}</div>}
                  </TableCell>
                  <TableCell className="max-w-96">
                    {reading.title && reading.url ? (
                      <a href={reading.url} target="_blank" rel="noopener noreferrer" className="font-medium underline-offset-2 hover:underline">
                        {reading.title}
                      </a>
                    ) : (
                      <span className="text-muted-foreground">{reading.fetchedAt ? 'No article fits' : 'Not looked up yet'}</span>
                    )}
                    {reading.extract && <p className="line-clamp-2 text-xs text-muted-foreground">{reading.extract}</p>}
                  </TableCell>
                  <TableCell className="whitespace-nowrap text-muted-foreground">
                    {reading.fetchedAt ? formatDate(reading.fetchedAt) : 'Never'}
                  </TableCell>
                  <TableCell>
                    <div className="flex flex-wrap gap-1">
                      {reading.hidden ? <Badge variant="destructive">Hidden</Badge> : <Badge variant="success">Shown</Badge>}
                      {reading.refreshRequested && <Badge variant="secondary">Refresh asked</Badge>}
                    </div>
                  </TableCell>
                  <TableCell className="text-right">
                    {pendingBan === `reading:${reading.topicId}` ? (
                      <BanReasonForm
                        verb="hide"
                        label={reading.topic}
                        onCancel={() => setPendingBan(null)}
                        onConfirm={(reason) =>
                          runAction(() => hideReading(reading.topicId, reason), `Hid the Quick read for ${reading.topic}.`, reloadReadings)
                        }
                      />
                    ) : (
                      <div className="flex justify-end gap-2">
                        <Button
                          size="sm"
                          variant="outline"
                          aria-label={`Refresh the Quick read for ${reading.topic}`}
                          disabled={acting || reading.fetchedAt === null || reading.refreshRequested}
                          onClick={() =>
                            runAction(
                              () => refreshReading(reading.topicId),
                              `The Quick read for ${reading.topic} will be looked up again within about 10 minutes.`,
                              reloadReadings,
                            )
                          }
                        >
                          Refresh
                        </Button>
                        {reading.hidden ? (
                          <Button
                            size="sm"
                            variant="outline"
                            aria-label={`Unhide the Quick read for ${reading.topic}`}
                            disabled={acting}
                            onClick={() =>
                              runAction(() => unhideReading(reading.topicId), `The Quick read for ${reading.topic} is shown again.`, reloadReadings)
                            }
                          >
                            Unhide
                          </Button>
                        ) : (
                          <Button
                            size="sm"
                            variant="destructive-outline"
                            aria-label={`Hide the Quick read for ${reading.topic}`}
                            onClick={() => setPendingBan(`reading:${reading.topicId}`)}
                          >
                            Hide
                          </Button>
                        )}
                      </div>
                    )}
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </div>
      </AdminSection>

      <AdminSection id="admin-actions" title="Recent admin actions" icon={<History />}>
        <div className="mb-3 flex justify-end">
          <Button variant="outline" size="sm" onClick={() => void exportAuditLog()} disabled={downloading}>
            <Download aria-hidden="true" />
            {downloading ? 'Preparing file...' : 'Download full log (CSV)'}
          </Button>
        </div>
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead scope="col">Date</TableHead>
              <TableHead scope="col">Admin</TableHead>
              <TableHead scope="col">Action</TableHead>
              <TableHead scope="col">Target</TableHead>
              <TableHead scope="col">IP</TableHead>
              <TableHead scope="col">Reason</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {actions.length === 0 && <EmptyRow columns={6}>{shown('Nothing yet.')}</EmptyRow>}
            {actions.map((entry) => (
              <TableRow key={entry.id}>
                <TableCell className="text-muted-foreground">{formatDate(entry.createdAt)}</TableCell>
                <TableCell>{entry.admin ?? 'Deleted account'}</TableCell>
                <TableCell>
                  <Badge variant={MILD_ACTIONS.includes(entry.action) ? 'secondary' : 'destructive'}>
                    {ACTION_LABELS[entry.action]}
                  </Badge>
                </TableCell>
                <TableCell className="font-mono text-xs">{entry.target}</TableCell>
                <TableCell className="font-mono text-xs text-muted-foreground">{entry.ip ?? 'Unknown'}</TableCell>
                <TableCell>{entry.reason ?? ''}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </AdminSection>

      <SecurityLogSection events={securityEvents} loaded={loaded} refreshing={reloadingLog} onRefresh={() => void reloadSecurityLog()} />
    </PageLayout>
  );
}
