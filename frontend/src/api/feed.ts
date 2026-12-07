// Typed wrappers around the backend's topic, interest and feed endpoints (see the README's
// "Feed API" table).

import { request } from './client';

// Matches Topic.java on the backend. Subjects (Math) have parentId null; sub-subjects
// (Algebra 2) have their subject's id. Picking a subject includes all of its sub-subjects.
export interface Topic {
  id: number;
  name: string;
  parentId: number | null;
  /** true if a user added it with the topic finder. The name was typed by a user: plain text only. */
  ai?: boolean;
  /**
   * true for a typed topic the AI review hasn't passed yet. Only the people who follow it see it
   * until then (the backend leaves it out for everyone else).
   */
  waiting?: boolean;
}

// Matches Video.java. title and channelTitle come from YouTube: only ever render them as plain
// text (normal JSX does this), never as HTML.
export interface Video {
  youtubeId: string;
  title: string;
  channelTitle: string;
  topicId: number;
  publishedAt: string;
  /** Length in seconds; null for videos saved before we looked lengths up. */
  durationSeconds?: number | null;
  /**
   * Why a signed-in viewer's feed brought this video forward, like "Practice: Algebra 2" or
   * "Toward level 3"; null otherwise. Can hold a topic name a user typed: plain text only.
   */
  boost?: string | null;
}

/**
 * The parts of a video the feed shows. A liked video opened from "Your videos" has no topic or
 * date, since it may not be in the feed pages loaded so far.
 */
export type FeedVideo = Pick<Video, 'youtubeId' | 'title' | 'channelTitle'> &
  Partial<Pick<Video, 'topicId' | 'publishedAt' | 'durationSeconds' | 'boost'>>;

/** One page of the feed for the picked topics. */
export interface FeedPage {
  videos: Video[];
  /** null when there are no more videos. */
  nextPage: number | null;
  /** True while videos for newly picked topics are still being found on YouTube. Check again soon. */
  fetching: boolean;
  /**
   * For a signed-in viewer, the moment (epoch milliseconds) their mastery boosts were worked out
   * at; send it back with the next pages so answering quizzes meanwhile doesn't move them. null for guests.
   */
  asOf?: number | null;
}

/**
 * The feed's length filter: any length, Shorts (up to a minute) or long (over a minute). Videos
 * whose length we don't know only show under any. Matches VideoLength.java.
 */
export type VideoLength = 'any' | 'short' | 'long';

/** A thumbs up or down on a video; no vote at all is null. */
export type VideoFeedback = 'liked' | 'disliked';

/** The few fields lists like the notebook and liked videos need to show and reopen a video. */
export interface SavedVideo {
  youtubeId: string;
  title: string;
  creator: string;
}

/** The signed-in user's liked and disliked videos, for "Your videos". */
export interface MyVideoFeedback {
  likedVideos: SavedVideo[];
  dislikedVideos: SavedVideo[];
}

/** Every subject and sub-subject. Public, so guests can use it too. */
export async function fetchTopics(): Promise<Topic[]> {
  const { topics } = await request<{ topics: Topic[] }>('/api/topics');
  return topics;
}

/** The logged-in user's saved topic ids (empty if they haven't picked any yet). */
export async function fetchMyInterests(): Promise<number[]> {
  const { topicIds } = await request<{ topicIds: number[] }>('/api/me/interests');
  return topicIds;
}

/** Replaces the logged-in user's interests and returns what was saved. */
export async function saveMyInterests(topicIds: number[]): Promise<number[]> {
  const res = await request<{ topicIds: number[] }>('/api/me/interests', {
    method: 'PUT',
    body: JSON.stringify({ topicIds }),
  });
  return res.topicIds;
}

/**
 * One page of the feed. Keep the same `seed` (and, signed in, the `asOf` the first page returned)
 * while scrolling so pages don't repeat; a new seed gives a new shuffle. Signed-in users' thumbs are applied by the backend; a guest's (kept in the
 * browser, see lib/guestVotes.ts) are passed as `guestVotes` so disliked videos are left out.
 * `length` is only sent when it isn't 'any', which is also what the backend assumes without it.
 */
export async function fetchFeed(
  topicIds: number[],
  seed: number,
  page: number,
  guestVotes?: { disliked: string[]; liked: string[] },
  asOf?: number | null,
  length: VideoLength = 'any',
): Promise<FeedPage> {
  const params = new URLSearchParams({ topics: topicIds.join(','), seed: String(seed), page: String(page) });
  if (length !== 'any') params.set('length', length);
  if (asOf != null) params.set('asOf', String(asOf));
  if (guestVotes?.disliked.length) params.set('disliked', guestVotes.disliked.join(','));
  if (guestVotes?.liked.length) params.set('liked', guestVotes.liked.join(','));
  return request<FeedPage>(`/api/feed?${params}`);
}

/** The signed-in user's private liked and disliked videos. */
export async function fetchMyVideoFeedback(): Promise<MyVideoFeedback> {
  return request<MyVideoFeedback>('/api/me/video-feedback');
}

/** Saves a vote, or clears it when feedback is null. */
export async function saveMyVideoFeedback(youtubeId: string, feedback: VideoFeedback | null): Promise<void> {
  const path = `/api/me/video-feedback/${encodeURIComponent(youtubeId)}`;
  if (feedback === null) {
    await request<void>(path, { method: 'DELETE' });
  } else {
    await request<void>(path, {
      method: 'PUT',
      body: JSON.stringify({ feedback }),
    });
  }
}
