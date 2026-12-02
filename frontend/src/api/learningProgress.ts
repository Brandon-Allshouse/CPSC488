import { downloadFile, request } from './client';

export type LearningStatus = 'planned' | 'in_progress' | 'completed';
export interface LearningItem {
  progress: {
    youtubeId: string;
    title: string;
    creator: string;
    status: LearningStatus;
    completedAt: string | null;
    reviewedAt: string | null;
    updatedAt: string;
  };
  reviewDueAt: string | null;
  dueForReview: boolean;
}
export interface LearningSnapshot {
  items: LearningItem[];
  summary: {
    total: number;
    planned: number;
    inProgress: number;
    completed: number;
    dueForReview: number;
    completionPercent: number;
  };
  reviewIntervalDays: number;
}

/** Loads progress and review dates for the signed-in user's notebook. */
export function fetchLearningProgress(): Promise<LearningSnapshot> {
  return request<LearningSnapshot>('/api/me/learning-progress');
}

/** Saves one video's status; the backend sets completion and review dates. */
export function setLearningStatus(youtubeId: string, status: LearningStatus): Promise<void> {
  return request<void>(`/api/me/learning-progress/${encodeURIComponent(youtubeId)}`, {
    method: 'PUT',
    body: JSON.stringify({ status }),
  });
}

/** Records a review of a completed video, which pushes its next review date out again. */
export function markLearningReviewed(youtubeId: string): Promise<void> {
  return request<void>(`/api/me/learning-progress/${encodeURIComponent(youtubeId)}/review`, { method: 'POST' });
}

/** Downloads the notebook's progress as a CSV file. */
export function downloadLearningProgress(): Promise<void> {
  return downloadFile('/api/me/learning-progress/export', 'text/csv', 'brainfeed-learning-progress.csv');
}
