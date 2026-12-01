// Reporting a video's AI summary or quiz as wrong (PUT /api/me/quiz-reports/{youtubeId}). Signed-in
// users only; admins see the reports on the admin page.

import { request } from './client';

/** Same list as QuizReportController.REASONS on the backend. */
export type ReportReason = 'wrong_answer' | 'confusing' | 'not_about_video' | 'other';

/** Same limit as QuizReportController.MAX_DETAILS. */
export const MAX_REPORT_DETAILS = 200;

/**
 * Sends (or replaces) your report on this video's summary and quiz. updated is true when it
 * replaced a report you sent before: there's only ever one per person and video.
 */
export async function reportQuiz(youtubeId: string, reason: ReportReason, details: string): Promise<{ updated: boolean }> {
  const trimmed = details.trim();
  return request<{ updated: boolean }>(`/api/me/quiz-reports/${encodeURIComponent(youtubeId)}`, {
    method: 'PUT',
    body: JSON.stringify({ reason, details: trimmed === '' ? null : trimmed }),
  });
}
