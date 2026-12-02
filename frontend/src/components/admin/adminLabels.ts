// Words the admin page shows for the backend's action and event names, and its date format.
import type { AdminAction, AiTopic, ReportedQuiz } from '../../api/admin';

export const ACTION_LABELS: Record<AdminAction['action'], string> = {
  ban_user: 'Banned user',
  unban_user: 'Unbanned user',
  ban_video: 'Banned video',
  unban_video: 'Unbanned video',
  remove_topic: 'Removed topic',
  approve_topic: 'Approved topic',
  rewrite_quiz: 'Rewrote quiz',
  dismiss_quiz_reports: 'Dismissed reports',
  refresh_reading: 'Refreshed Quick read',
  hide_reading: 'Hid Quick read',
  unhide_reading: 'Unhid Quick read',
};

// Who can see a typed topic (the AI-added topics table's "Seen by" column).
export const TOPIC_STATUS_LABELS: Record<AiTopic['status'], string> = {
  listed: 'Everyone',
  waiting: 'Followers only: AI check not done yet',
  held: 'Followers only: held for you',
};

// Actions that undo or keep things rather than take them away get the quieter badge.
export const MILD_ACTIONS: AdminAction['action'][] = [
  'unban_user',
  'unban_video',
  'approve_topic',
  'dismiss_quiz_reports',
  'refresh_reading',
  'unhide_reading',
];

export const REPORT_REASON_LABELS: [keyof ReportedQuiz['reasons'], string][] = [
  ['wrongAnswer', 'Wrong answer'],
  ['confusing', 'Confusing'],
  ['notAboutVideo', 'Not about the video'],
  ['other', 'Other'],
];

// Friendlier names for the events in the security log (SecurityLog.java). Anything not listed is
// shown as it's written in the log.
export const SECURITY_EVENT_LABELS: Record<string, string> = {
  login: 'Log in',
  logout: 'Log out',
  register: 'Sign up',
  admin_access: 'Admin page access',
  cross_site_write: 'Cross-site request blocked',
  admin_ban_user: 'Ban user',
  admin_unban_user: 'Unban user',
  admin_ban_video: 'Ban video',
  admin_unban_video: 'Unban video',
  admin_remove_topic: 'Remove topic',
  admin_approve_topic: 'Approve topic',
  admin_rewrite_quiz: 'Rewrite quiz',
  admin_dismiss_quiz_reports: 'Dismiss quiz reports',
  admin_refresh_reading: 'Refresh Quick read',
  admin_hide_reading: 'Hide Quick read',
  admin_unhide_reading: 'Unhide Quick read',
  login_password: 'Password OK, code next',
  account_delete: 'Delete account',
  account_deleted: 'Account deleted',
  password_change: 'Change password',
  username_change: 'Change username',
  mfa_setup_started: 'Two-step setup started',
  mfa_enable: 'Turn on two-step',
  mfa_enabled: 'Two-step turned on',
  mfa_disabled: 'Two-step turned off',
  mfa_recovery_code_used: 'Recovery code used',
  mfa_recovery_codes_replaced: 'New recovery codes',
  leaderboard_visibility: 'Leaderboard setting changed',
  audit_log_export: 'Audit log downloaded',
  topic_add: 'Add topic',
  topic_added: 'AI topic added',
  quiz_report: 'Quiz reported',
  quiz_answer_rate_limited: 'Too many quiz answers',
  quiz_report_rate_limited: 'Too many quiz reports',
  missed_question_retry_rate_limited: 'Too many retries',
  leaderboard_rate_limited: 'Too many leaderboard requests',
};

// A date in the admin's own locale, without the time.
export function formatDate(value: string) {
  return new Date(value).toLocaleDateString();
}
