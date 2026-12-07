import { type FormEvent, type KeyboardEvent, useEffect, useRef, useState } from 'react';
import { CircleAlert, CircleCheck, Flag, Loader2, ShieldAlert, ShieldOff, Sparkles } from 'lucide-react';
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
  isTwoStepRequired,
  refreshReading,
  removeAiTopic,
  rewriteQuiz,
  searchReadings,
  searchUsers,
  searchVideos,
  SECURITY_LOG_SHOWN,
  unbanUser,
  unbanVideo,
  unhideReading,
  type AdminAction,
  type AdminActionType,
  type AdminReading,
  type AdminStats,
  type AdminUser,
  type AdminVideo,
  type AiTopic,
  type BannedVideo,
  type BlockedPicture,
  type ReadingSourceFilter,
  type ReadingStatusFilter,
  type ReportedQuiz,
  type SecurityEvent,
  type UserStatusFilter,
} from '../api/admin';
import { ApiError, HttpStatus, isSessionExpired } from '../api/client';
import { fetchMfaStatus } from '../api/mfa';
import { parseYoutubeId } from '../validation';
import ActivityTab, { type ActivityView } from '@/components/admin/ActivityTab';
import AdminOverview from '@/components/admin/AdminOverview';
import { TwoStepRequired, type TabState } from '@/components/admin/AdminParts';
import { needsReview, type TopicStatusFilter } from '@/components/admin/adminLabels';
import QuizReportsTab from '@/components/admin/QuizReportsTab';
import FlashcardsTab from '@/components/admin/FlashcardsTab';
import QuickChecksTab from '@/components/admin/QuickChecksTab';
import ReadingsTab from '@/components/admin/ReadingsTab';
import TopicsTab from '@/components/admin/TopicsTab';
import UsersTab from '@/components/admin/UsersTab';
import VideosTab from '@/components/admin/VideosTab';
import PageLayout, { type PageNavigation } from '@/components/layout/PageLayout';
import { Alert } from '@/components/ui/alert';
import { Button } from '@/components/ui/button';
import { cn } from '@/lib/utils';

const TABS = [
  { key: 'users', label: 'Users' },
  { key: 'videos', label: 'Videos' },
  { key: 'topics', label: 'Topics' },
  { key: 'quizzes', label: 'Reported quizzes' },
  { key: 'readings', label: 'Quick reads' },
  { key: 'flashcards', label: 'Flashcards' },
  { key: 'quickChecks', label: 'Quick checks' },
  { key: 'activity', label: 'Activity' },
] as const;

export type AdminTab = (typeof TABS)[number]['key'];

// Where the open tab is remembered for this browser tab, so coming back to the page keeps it.
export const ADMIN_TAB_KEY = 'brainfeed.admin.tab';

// The remembered tab, or Users. Storage can be off or throw (private windows), which just means
// starting on Users.
function savedTab(): AdminTab {
  try {
    const saved = sessionStorage.getItem(ADMIN_TAB_KEY);
    return TABS.find((tab) => tab.key === saved)?.key ?? 'users';
  } catch {
    return 'users';
  }
}

// The page's state and requests live here; each tab's list is drawn by its own component in
// components/admin. Only reachable from the profile menu when user.admin is true. Hiding the menu
// item is just convenience: every request here is checked again by the backend, which answers 403
// to non-admins.
export default function AdminPage(navigation: PageNavigation) {
  const { user, onLogout } = navigation;
  const [tab, setTab] = useState<AdminTab>(savedTab);
  const [stats, setStats] = useState<AdminStats | null>(null);
  const [userSearch, setUserSearch] = useState('');
  const [userStatus, setUserStatus] = useState<UserStatusFilter>('all');
  const [users, setUsers] = useState<AdminUser[]>([]);
  const [videoSearch, setVideoSearch] = useState('');
  const [videoTopic, setVideoTopic] = useState<number | null>(null);
  const [videos, setVideos] = useState<AdminVideo[]>([]);
  const [bannedVideos, setBannedVideos] = useState<BannedVideo[]>([]);
  const [actions, setActions] = useState<AdminAction[]>([]);
  const [actionType, setActionType] = useState<AdminActionType | 'all'>('all');
  const [actionSearch, setActionSearch] = useState('');
  const [aiTopics, setAiTopics] = useState<AiTopic[]>([]);
  // Kept here rather than in the tabs so an attention tile can open a tab already filtered.
  const [topicStatus, setTopicStatus] = useState<TopicStatusFilter>('all');
  const [activityView, setActivityView] = useState<ActivityView>('actions');
  const [failuresOnly, setFailuresOnly] = useState(false);
  const [reportedQuizzes, setReportedQuizzes] = useState<ReportedQuiz[]>([]);
  const [readingSearch, setReadingSearch] = useState('');
  const [readingStatus, setReadingStatus] = useState<ReadingStatusFilter>('all');
  const [readingSource, setReadingSource] = useState<ReadingSourceFilter>('all');
  const [readings, setReadings] = useState<AdminReading[]>([]);
  const [blockedPictures, setBlockedPictures] = useState<BlockedPicture[]>([]);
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
  const actionSearchRun = useRef(0);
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

  // Remember the open tab. Storage errors are ignored: the page works the same without it.
  useEffect(() => {
    try {
      sessionStorage.setItem(ADMIN_TAB_KEY, tab);
    } catch {
      // nothing to do
    }
  }, [tab]);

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
    const [newStats, newBanned, newTopics, newEvents, newReports, newPictures] = await Promise.all([
      fetchAdminStats(),
      fetchBannedVideos(),
      fetchAiTopics(),
      fetchSecurityLog(),
      fetchReportedQuizzes(),
      fetchBlockedPictures(),
      reloadActions(),
    ]);
    setStats(newStats);
    setBannedVideos(newBanned);
    setBlockedPictures(newPictures);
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

  // Runs a ban or unban, then reloads what it changed. Shows the outcome either way. One at a
  // time: the ref catches a double click that lands before the buttons re-render disabled.
  async function runAction(action: () => Promise<void>, done: string, reload: () => Promise<void> = async () => {}) {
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
  // A filter that was just changed is passed in, since the state holding it updates a render later.
  const reloadUsers = (status = userStatus) => {
    const run = ++userSearchRun.current;
    return searchUsers(userSearch, status).then((found) => {
      if (run === userSearchRun.current) setUsers(found);
    });
  };
  // Same as reloadUsers, for the videos table.
  const reloadVideos = (topicId = videoTopic) => {
    const run = ++videoSearchRun.current;
    return searchVideos(videoSearch, topicId).then((found) => {
      if (run === videoSearchRun.current) setVideos(found);
    });
  };

  // Same as reloadUsers, for the Quick reads table.
  const reloadReadings = (status = readingStatus, source = readingSource) => {
    const run = ++readingSearchRun.current;
    return searchReadings(readingSearch, status, source).then((found) => {
      if (run === readingSearchRun.current) setReadings(found);
    });
  };

  // Same as reloadUsers, for the admin actions table.
  const reloadActions = (action = actionType) => {
    const run = ++actionSearchRun.current;
    return fetchAdminActions({ action, search: actionSearch }).then((found) => {
      if (run === actionSearchRun.current) setActions(found);
    });
  };

  // Runs a search right away (a filter was picked or a search submitted), showing any error at
  // the top of the page.
  function search(reload: () => Promise<void>) {
    setError(null);
    reload().catch(handleError);
  }

  // The search forms run their search on submit.
  const onSubmit = (reload: () => Promise<void>) => (e: FormEvent) => {
    e.preventDefault();
    search(reload);
  };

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

  // Arrow keys, Home and End move focus between tabs, as screen reader users expect from a tab
  // list. Only the open tab is in the Tab order; Enter or Space opens the focused one.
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

  // Switching tabs closes any open reason form, since its row is no longer on screen.
  function openTab(key: AdminTab) {
    setTab(key);
    setPendingBan(null);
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

  // Counts for the attention tiles and tab badges, all from lists already loaded.
  const topicsToReview = aiTopics.filter(needsReview).length;
  const failedEvents = securityEvents.filter((event) => event.outcome === 'failure').length;
  const badges: Partial<Record<AdminTab, [number, string]>> = {
    topics: [topicsToReview, 'need review'],
    quizzes: [reportedQuizzes.length, 'reported'],
  };

  const tabState: TabState = { loaded, acting, pending: pendingBan, onPending: setPendingBan };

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

      <AdminOverview
        stats={stats}
        attention={[
          {
            label: 'Topics to review',
            count: loaded ? topicsToReview : undefined,
            hint: 'Waiting for the AI check or held for you',
            icon: <Sparkles />,
            onOpen: () => { setTopicStatus('review'); openTab('topics'); },
          },
          {
            label: 'Reported quizzes',
            count: loaded ? reportedQuizzes.length : undefined,
            hint: 'Summaries and quizzes users flagged',
            icon: <Flag />,
            onOpen: () => openTab('quizzes'),
          },
          {
            label: 'Failed security events',
            count: loaded ? failedEvents : undefined,
            hint: `In the newest ${SECURITY_LOG_SHOWN} log lines`,
            icon: <ShieldAlert />,
            onOpen: () => { setActivityView('security'); setFailuresOnly(true); openTab('activity'); },
          },
        ]}
      />

      <div role="tablist" aria-label="Admin tools" className="flex gap-1 overflow-x-auto border-b" onKeyDown={moveTabFocus}>
        {TABS.map(({ key, label }) => {
          const [count, what] = badges[key] ?? [0, ''];
          return (
            <button
              key={key}
              type="button"
              role="tab"
              id={`admin-tab-${key}`}
              aria-selected={tab === key}
              tabIndex={tab === key ? 0 : -1}
              aria-controls="admin-panel"
              className={cn(
                '-mb-px flex cursor-pointer items-center gap-1.5 border-b-2 border-transparent px-4 py-2 text-sm font-medium whitespace-nowrap text-muted-foreground transition-colors duration-150 hover:text-foreground',
                tab === key && 'rounded-t-md border-primary bg-primary-soft text-primary hover:text-primary',
              )}
              onClick={() => { if (key !== tab) openTab(key); }}
            >
              {label}
              {loaded && count > 0 && (
                <>
                  <span aria-hidden="true" className="rounded-full bg-primary-soft px-1.5 text-xs text-primary tabular-nums">{count}</span>
                  <span className="sr-only">{`, ${count} ${what}`}</span>
                </>
              )}
            </button>
          );
        })}
      </div>

      <div id="admin-panel" role="tabpanel" aria-labelledby={`admin-tab-${tab}`} className="flex flex-col gap-4">
        {tab === 'users' && (
          <UsersTab
            {...tabState}
            users={users}
            selfId={user.id}
            search={userSearch}
            onSearchChange={setUserSearch}
            onSearch={onSubmit(() => reloadUsers())}
            status={userStatus}
            onStatusChange={(status) => { setUserStatus(status); search(() => reloadUsers(status)); }}
            onBan={(row, reason) => runAction(() => banUser(row.id, reason), `Banned ${row.username}.`, () => reloadUsers())}
            onUnban={(row) => runAction(() => unbanUser(row.id), `Unbanned ${row.username}.`, () => reloadUsers())}
          />
        )}
        {tab === 'videos' && (
          <VideosTab
            {...tabState}
            videos={videos}
            bannedVideos={bannedVideos}
            search={videoSearch}
            onSearchChange={setVideoSearch}
            onSearch={onSubmit(() => reloadVideos())}
            topicId={videoTopic}
            onTopicChange={(topicId) => { setVideoTopic(topicId); search(() => reloadVideos(topicId)); }}
            link={videoLink}
            onLinkChange={setVideoLink}
            linkReason={videoLinkReason}
            onLinkReasonChange={setVideoLinkReason}
            onBanLink={submitVideoLink}
            onBan={(video, reason) => runAction(() => banVideo(video.youtubeId, reason), `Banned "${video.title}".`, () => reloadVideos())}
            onUnban={(video) =>
              runAction(() => unbanVideo(video.youtubeId), `Unbanned ${video.title ?? video.youtubeId}.`, () => reloadVideos())
            }
          />
        )}
        {tab === 'topics' && (
          <TopicsTab
            {...tabState}
            topics={aiTopics}
            status={topicStatus}
            onStatusChange={setTopicStatus}
            onApprove={(topic) => runAction(() => approveAiTopic(topic.id), `Approved "${topic.name}".`)}
            onRemove={(topic, reason) => runAction(() => removeAiTopic(topic.id, reason), `Removed "${topic.name}".`)}
          />
        )}
        {tab === 'quizzes' && (
          <QuizReportsTab
            {...tabState}
            quizzes={reportedQuizzes}
            onRewrite={(quiz, reason) => runAction(() => rewriteQuiz(quiz.youtubeId, reason), `The quiz for "${quiz.title}" will be written again.`)}
            onDismiss={(quiz, reason) => runAction(() => dismissQuizReports(quiz.youtubeId, reason), `Dismissed the reports on "${quiz.title}".`)}
          />
        )}
        {tab === 'readings' && (
          <ReadingsTab
            {...tabState}
            readings={readings}
            search={readingSearch}
            onSearchChange={setReadingSearch}
            onSearch={onSubmit(() => reloadReadings())}
            status={readingStatus}
            onStatusChange={(status) => { setReadingStatus(status); search(() => reloadReadings(status)); }}
            source={readingSource}
            onSourceChange={(source) => { setReadingSource(source); search(() => reloadReadings(readingStatus, source)); }}
            onRefresh={(reading) =>
              runAction(
                () => refreshReading(reading.topicId, reading.source),
                `The ${reading.sourceName} Quick read for ${reading.topic} will be looked up again within about 10 minutes.`,
                () => reloadReadings(),
              )
            }
            onHide={(reading, reason) =>
              runAction(
                () => hideReading(reading.topicId, reason, reading.source),
                `Hid the ${reading.sourceName} Quick read for ${reading.topic}.`,
                () => reloadReadings(),
              )
            }
            // A topic hidden as a whole is unhidden as a whole; otherwise just this source's reading.
            onUnhide={(reading) =>
              runAction(
                () => (reading.topicHidden ? unhideReading(reading.topicId) : unhideReading(reading.topicId, reading.source)),
                reading.topicHidden
                  ? `The Quick reads for ${reading.topic} are shown again.`
                  : `The ${reading.sourceName} Quick read for ${reading.topic} is shown again.`,
                () => reloadReadings(),
              )
            }
            blockedPictures={blockedPictures}
            onHidePicture={(reading, reason) =>
              runAction(
                () => hidePicture(reading.topicId, reading.source, reason),
                `Hid the picture on the ${reading.sourceName} Quick read for ${reading.topic}. Refreshes won't bring it back.`,
                () => reloadReadings(),
              )
            }
            onAllowPicture={(picture) =>
              runAction(
                () => allowPicture(picture.id),
                `${picture.file} is allowed again. Quick reads get it back the next time they're looked up.`,
                () => reloadReadings(),
              )
            }
          />
        )}
        {/* Loads its own list, since it's only needed when opened. */}
        {tab === 'flashcards' && <FlashcardsTab onSessionExpired={onLogout} />}
        {tab === 'quickChecks' && <QuickChecksTab onSessionExpired={onLogout} />}
        {tab === 'activity' && (
          <ActivityTab
            loaded={loaded}
            view={activityView}
            onViewChange={setActivityView}
            actions={actions}
            actionType={actionType}
            onActionTypeChange={(action) => { setActionType(action); search(() => reloadActions(action)); }}
            actionSearch={actionSearch}
            onActionSearchChange={setActionSearch}
            onActionSearch={onSubmit(() => reloadActions())}
            downloading={downloading}
            onDownload={() => void exportAuditLog()}
            events={securityEvents}
            failuresOnly={failuresOnly}
            onFailuresOnlyChange={setFailuresOnly}
            refreshingLog={reloadingLog}
            onRefreshLog={() => void reloadSecurityLog()}
          />
        )}
      </div>
    </PageLayout>
  );
}
