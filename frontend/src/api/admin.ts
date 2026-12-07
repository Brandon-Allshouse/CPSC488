// Typed wrappers around the backend's /api/admin endpoints (see the README's "Admin API" table).
// Every one of them returns 403 unless the logged-in user is an admin.

import { ApiError, downloadFile, HttpStatus, request } from './client';
import type { QuestionType } from '../lib/questionTypes';
import { isArticleUrl, isFilePageUrl, withSafeImage, type ReadingImage, type ReadingSourceId } from './readings';

// The 403 message every /api/admin request gets from an admin who hasn't turned on two-step
// verification. Must match AdminController.TWO_STEP_REQUIRED on the backend word for word, since
// it's the only way to tell it apart from the plain "Admins only." 403.
export const TWO_STEP_REQUIRED = 'Turn on two-step verification on the Account page to use the admin tools.';

/** True when an admin request was refused only because the admin's two-step verification is off. */
export function isTwoStepRequired(err: unknown): boolean {
  return err instanceof ApiError && err.status === HttpStatus.Forbidden && err.message === TWO_STEP_REQUIRED;
}

/** The counts at the top of the admin page. */
export interface AdminStats {
  users: number;
  bannedUsers: number;
  admins: number;
  videos: number;
  bannedVideos: number;
}

/** One account in the admin users table, with the fields only admins may see. */
export interface AdminUser {
  id: number;
  username: string;
  email: string;
  createdAt: string;
  admin: boolean;
  bannedAt: string | null;
  banReason: string | null;
  // Where the account was created and last logged in from. null for accounts from before IPs
  // were recorded. Personal data: only admins ever get these.
  signupIp: string | null;
  lastLoginIp: string | null;
  lastLoginAt: string | null;
}

/** A feed video as the admin video search lists it, ready to ban. */
export interface AdminVideo {
  youtubeId: string;
  title: string;
  channelTitle: string;
  topic: string;
}

/** A video kept out of every feed, with who banned it and why. */
export interface BannedVideo {
  youtubeId: string;
  // null when the video was banned before we ever fetched it
  title: string | null;
  reason: string;
  // null if the admin's account was deleted
  bannedBy: string | null;
  bannedAt: string;
}

/** One row of the admin audit log (also what the CSV export holds). */
export interface AdminAction {
  id: number;
  admin: string | null;
  action:
    | 'ban_user'
    | 'unban_user'
    | 'ban_video'
    | 'unban_video'
    | 'remove_topic'
    | 'approve_topic'
    | 'rewrite_quiz'
    | 'dismiss_quiz_reports'
    | 'refresh_reading'
    | 'hide_reading'
    | 'unhide_reading'
    | 'rewrite_flashcards'
    | 'hide_picture'
    | 'allow_picture'
    | 'rewrite_quick_checks';
  target: string;
  reason: string | null;
  // where the admin did it from
  ip: string | null;
  createdAt: string;
}

// One line of the security log file (SecurityLogFile.java): logins, failed logins, admin actions
// and denied admin access. user is the account id, and user, ip and detail are "-" when unknown.
// Every field is plain text from the server log: show it as text only.
export interface SecurityEvent {
  time: string;
  event: string;
  outcome: 'success' | 'failure';
  user: string;
  ip: string;
  detail: string;
}

// A topic a user added with the AI topic finder. addedBy is null if that account was deleted;
// picks is how many users have it as an interest. The name was typed by a user: plain text only.
export interface AiTopic {
  id: number;
  name: string;
  /** null for a subject */
  subject: string | null;
  addedBy: string | null;
  createdAt: string;
  picks: number;
  /**
   * listed: everyone sees it. waiting: the AI review hasn't run yet. held: the review couldn't
   * clear it. Only its followers see a waiting or held topic until an admin approves it.
   */
  status: 'listed' | 'waiting' | 'held';
}

// The most rows the user, video, Quick read and admin action searches send back
// (AdminController.SEARCH_LIMIT). A list this long probably has more the admin can't see yet.
export const ADMIN_SEARCH_LIMIT = 50;

/** Which users the users table asks for. */
export type UserStatusFilter = 'all' | 'active' | 'banned' | 'admin';

/** Which Quick reads the table asks for: refresh = a refresh is waiting, missing = no article fits. */
export type ReadingStatusFilter = 'all' | 'shown' | 'hidden' | 'refresh' | 'missing';

/** One kind of admin action, as the backend names it. */
export type AdminActionType = AdminAction['action'];

// Builds a query string from the filters that are set. Left-out values ('all' or empty) aren't
// sent at all, so the backend uses its default and the old URLs stay the same.
function withParams(path: string, params: Record<string, string | undefined>): string {
  const set = Object.entries(params).filter((entry): entry is [string, string] => entry[1] !== undefined && entry[1] !== '');
  return set.length === 0 ? path : `${path}?${new URLSearchParams(set)}`;
}

/** The counts for the Overview tiles: users, banned users, admins, videos and banned videos. */
export async function fetchAdminStats(): Promise<AdminStats> {
  return request<AdminStats>('/api/admin/stats');
}

/**
 * Users whose username, email or either IP matches `search`, newest first (at most 50). `status`
 * narrows it to active, banned or admin accounts on the server, so it isn't only the first 50.
 */
export async function searchUsers(search: string, status: UserStatusFilter = 'all'): Promise<AdminUser[]> {
  const path = withParams('/api/admin/users', { q: search, status: status === 'all' ? undefined : status });
  const { users } = await request<{ users: AdminUser[] }>(path);
  return users;
}

/** Bans a user: ends their sessions and blocks their login. The reason goes in the admin log. */
export async function banUser(userId: number, reason: string): Promise<void> {
  await request<void>(`/api/admin/users/${userId}/ban`, { method: 'PUT', body: JSON.stringify({ reason }) });
}

/** Lifts a user's ban so they can log in again. */
export async function unbanUser(userId: number): Promise<void> {
  await request<void>(`/api/admin/users/${userId}/ban`, { method: 'DELETE' });
}

/**
 * Videos in the feed whose title, channel or id matches `search`, newest first (at most 50).
 * `topicId` keeps one topic's videos; a subject's id includes its sub-topics.
 */
export async function searchVideos(search: string, topicId: number | null = null): Promise<AdminVideo[]> {
  const path = withParams('/api/admin/videos', { q: search, topic: topicId === null ? undefined : String(topicId) });
  const { videos } = await request<{ videos: AdminVideo[] }>(path);
  return videos;
}

/** Every banned video, with who banned it and why. */
export async function fetchBannedVideos(): Promise<BannedVideo[]> {
  const { videos } = await request<{ videos: BannedVideo[] }>('/api/admin/banned-videos');
  return videos;
}

/** Bans a video by id: it leaves the feed and is never fetched again. Works for ids not in the feed yet. */
export async function banVideo(youtubeId: string, reason: string): Promise<void> {
  await request<void>(`/api/admin/banned-videos/${encodeURIComponent(youtubeId)}`, {
    method: 'PUT',
    body: JSON.stringify({ reason }),
  });
}

/** Unbans a video; it comes back the next time its topic is refreshed. */
export async function unbanVideo(youtubeId: string): Promise<void> {
  await request<void>(`/api/admin/banned-videos/${encodeURIComponent(youtubeId)}`, { method: 'DELETE' });
}

/**
 * The 50 newest admin actions (bans, removals, quiz and Quick read fixes), optionally only one
 * kind and only ones whose admin, target or reason matches `search`. The CSV has them all.
 */
export async function fetchAdminActions(
  filter: { action?: AdminActionType | 'all'; search?: string } = {},
): Promise<AdminAction[]> {
  const path = withParams('/api/admin/actions', {
    action: filter.action === 'all' ? undefined : filter.action,
    q: filter.search,
  });
  const { actions } = await request<{ actions: AdminAction[] }>(path);
  return actions;
}

// How many security log entries the admin page asks for, same as AdminController.SECURITY_LOG_DEFAULT.
export const SECURITY_LOG_SHOWN = 100;

/** The newest entries of the security log file, newest first (the server sends at most 500). */
export async function fetchSecurityLog(limit = SECURITY_LOG_SHOWN): Promise<SecurityEvent[]> {
  const { events } = await request<{ events: SecurityEvent[] }>(`/api/admin/security-log?limit=${limit}`);
  return events;
}

// Only names the backend builds (AuditLogExport.fileName) are used; anything else falls back.
const SAFE_FILE_NAME = /filename="([A-Za-z0-9._-]{1,100})"/;

/**
 * Downloads the whole admin audit log as a CSV file. The name comes from the backend when it's one
 * of ours, else a fixed one.
 */
export function downloadAuditLog(): Promise<void> {
  return downloadFile('/api/admin/actions/export', 'text/csv', 'brainfeed-audit-log.csv', (header) => SAFE_FILE_NAME.exec(header)?.[1]);
}

/** Topics users added with the topic finder, for the admin page's review table. */
export async function fetchAiTopics(): Promise<AiTopic[]> {
  const { topics } = await request<{ topics: AiTopic[] }>('/api/admin/topics');
  return topics;
}

/** Lets everyone see a typed topic that's waiting for the AI review or that the review held back. */
export async function approveAiTopic(topicId: number): Promise<void> {
  await request<void>(`/api/admin/topics/${topicId}/approve`, { method: 'POST' });
}

/** Removes an AI-added topic (and its topics, if it's a subject) and blocks the name. */
export async function removeAiTopic(topicId: number, reason: string): Promise<void> {
  await request<void>(`/api/admin/topics/${topicId}`, { method: 'DELETE', body: JSON.stringify({ reason }) });
}

// A video whose AI summary or quiz users reported (GET /api/admin/quiz-reports), most reported
// first. Unlike the public study endpoint, the questions include the answer and explanation, so
// admins can judge them. summary, questions and details were written by the LLM or by users:
// show them as plain text only.
export interface ReportedQuiz {
  youtubeId: string;
  title: string;
  reports: number;
  lastReportedAt: string;
  reasons: { wrongAnswer: number; confusing: number; notAboutVideo: number; other: number };
  /** The newest few things reporters typed, newest first. */
  details: string[];
  summary: string;
  // type: see StudyQuestion.type; missing means multiple choice
  questions: { type?: QuestionType; question: string; options: string[]; answerIndex: number; explanation: string }[];
  source: 'transcript' | 'description' | null;
  writtenAt: string;
}

// One topic's Quick read from one source, as admins see it (GET /api/admin/readings). title,
// extract and url are null when nothing fits; fetchedAt is null when the source hasn't looked the
// topic up yet. The text is from a wiki or a paper: plain text only.
export interface AdminReading {
  topicId: number;
  topic: string;
  /** null for a subject */
  subject: string | null;
  source: ReadingSourceId;
  sourceName: string;
  /** the stored reading's id, null when there's no row yet */
  readingId: number | null;
  title: string | null;
  extract: string | null;
  url: string | null;
  fetchedAt: string | null;
  /** not shown to readers: this reading was hidden, or the whole topic's were (topicHidden) */
  hidden: boolean;
  topicHidden: boolean;
  /** waiting for ReadingRefresher's next run */
  refreshRequested: boolean;
  /** the reading's Commons picture with its credit, or null; checked like the feed's (withSafeImage) */
  image?: ReadingImage | null;
}

// A Commons file an admin hid from Quick reads (GET /api/admin/blocked-pictures). The file name
// came from Commons and the rest from admins: plain text only. filePage is null if it isn't a
// Commons link we'd build ourselves.
export interface BlockedPicture {
  id: number;
  file: string;
  filePage: string | null;
  /** the reading it was hidden on, like "Photosynthesis - Wikipedia" */
  hiddenFrom: string | null;
  reason: string;
  /** null once that admin's account is deleted */
  blockedBy: string | null;
  blockedAt: string;
}

/** The ?source= filter on the admin Quick reads list. */
export type ReadingSourceFilter = 'all' | ReadingSourceId;

/** Summaries and quizzes users reported, most reported first, answers included. */
export async function fetchReportedQuizzes(): Promise<ReportedQuiz[]> {
  const { quizzes } = await request<{ quizzes: ReportedQuiz[] }>('/api/admin/quiz-reports');
  return quizzes;
}

/** Deletes the summary and quiz (and its reports); it's written again the next time it's opened. */
export async function rewriteQuiz(youtubeId: string, reason: string): Promise<void> {
  await request<void>(`/api/admin/quiz-reports/${encodeURIComponent(youtubeId)}/rewrite`, {
    method: 'POST',
    body: JSON.stringify({ reason }),
  });
}

/** Clears the reports and keeps the quiz. */
export async function dismissQuizReports(youtubeId: string, reason: string): Promise<void> {
  await request<void>(`/api/admin/quiz-reports/${encodeURIComponent(youtubeId)}`, {
    method: 'DELETE',
    body: JSON.stringify({ reason }),
  });
}

/**
 * Quick reads whose topic matches `search`, one row per topic and source, including hidden ones
 * and topics with nothing found (at most 50). `status` keeps only shown, hidden, refresh-asked or
 * empty ones; `source` keeps one source's.
 */
export async function searchReadings(
  search: string,
  status: ReadingStatusFilter = 'all',
  source: ReadingSourceFilter = 'all',
): Promise<AdminReading[]> {
  const path = withParams('/api/admin/readings', {
    q: search,
    status: status === 'all' ? undefined : status,
    source: source === 'all' ? undefined : source,
  });
  const { readings } = await request<{ readings: AdminReading[] }>(path);
  // Same checks as the feed's Quick reads: a bad link is dropped, so it can't become a javascript:
  // or off-site link on the admin page, and so is a picture that isn't from Commons.
  return readings.map((reading) =>
    withSafeImage(reading.url === null || isArticleUrl(reading.url, reading.source) ? reading : { ...reading, url: null }),
  );
}

/**
 * Hides the Commons picture on the topic's Quick read from `source`, everywhere that file shows,
 * and keeps refreshes from bringing it back. The reading stays. The reason goes in the admin log.
 */
export async function hidePicture(topicId: number, source: ReadingSourceId, reason: string): Promise<void> {
  await request<void>(withParams(`/api/admin/readings/${topicId}/picture-hidden`, { source }), {
    method: 'PUT',
    body: JSON.stringify({ reason }),
  });
}

/** The Commons files admins hid, newest first. */
export async function fetchBlockedPictures(): Promise<BlockedPicture[]> {
  const { pictures } = await request<{ pictures: BlockedPicture[] }>('/api/admin/blocked-pictures');
  return pictures.map((picture) => (isFilePageUrl(picture.filePage) ? picture : { ...picture, filePage: null }));
}

/** Lets a hidden Commons file show again; readings get it back the next time they're looked up. */
export async function allowPicture(id: number): Promise<void> {
  await request<void>(`/api/admin/blocked-pictures/${encodeURIComponent(id)}`, { method: 'DELETE' });
}

// ?source=wikibooks for one source's reading; without it the action covers the whole topic.
function readingPath(topicId: number, action: 'refresh' | 'hidden', source?: ReadingSourceId) {
  return withParams(`/api/admin/readings/${topicId}/${action}`, { source });
}

/**
 * Has the reading from `source` (every source's, without one) looked up again on the refresher's
 * next run (within about 10 minutes).
 */
export async function refreshReading(topicId: number, source?: ReadingSourceId): Promise<void> {
  await request<void>(readingPath(topicId, 'refresh', source), { method: 'POST' });
}

/**
 * Stops showing the topic's Quick read from `source` (every source's, without one), even after
 * refreshes. The reason goes in the admin log.
 */
export async function hideReading(topicId: number, reason: string, source?: ReadingSourceId): Promise<void> {
  await request<void>(readingPath(topicId, 'hidden', source), { method: 'PUT', body: JSON.stringify({ reason }) });
}

/** Shows a hidden Quick read again: the one from `source`, or without one, the whole topic's. */
export async function unhideReading(topicId: number, source?: ReadingSourceId): Promise<void> {
  await request<void>(readingPath(topicId, 'hidden', source), { method: 'DELETE' });
}
