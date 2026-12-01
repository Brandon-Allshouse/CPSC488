import type { VideoFeedback } from '../api/feed';

// A guest's thumbs, kept in this browser only. The feed sends the dislikes and likes along with
// each request so the backend can leave disliked videos out and show less from those channels.
// Signed-in users' votes are saved on the server instead; these are never sent for them, and are
// deleted when someone signs in.

const STORAGE_KEY = 'brainfeed-guest-votes';
/** Same cap as FeedController.MAX_GUEST_VOTES: the newest 50 of each kind are kept. */
export const MAX_GUEST_VOTES = 50;
// Same pattern as the backend's YouTube id check. Storage can be edited by hand, so anything else is dropped.
const VIDEO_ID = /^[A-Za-z0-9_-]{11}$/;

/** Oldest first, so the newest votes are the ones kept when a list is full. */
export interface GuestVotes {
  disliked: string[];
  liked: string[];
}

// Keeps only well-formed video ids, without repeats, and at most the newest MAX_GUEST_VOTES.
function cleanList(value: unknown): string[] {
  if (!Array.isArray(value)) return [];
  const ids = value.filter((id): id is string => typeof id === 'string' && VIDEO_ID.test(id));
  return [...new Set(ids)].slice(-MAX_GUEST_VOTES);
}

// Private windows can block storage. Then the votes are kept here instead, so they still shape
// the feed until the page reloads.
let inMemory: GuestVotes | null = null;

/** The guest's votes on this browser. Empty if there are none or the stored value was tampered with. */
export function loadGuestVotes(): GuestVotes {
  if (inMemory) return inMemory;
  try {
    const parsed: unknown = JSON.parse(localStorage.getItem(STORAGE_KEY) ?? '{}');
    const stored = typeof parsed === 'object' && parsed !== null ? (parsed as Record<string, unknown>) : {};
    const disliked = cleanList(stored.disliked);
    // A video can only be one or the other; dislike wins, same as the backend.
    const liked = cleanList(stored.liked).filter((id) => !disliked.includes(id));
    return { disliked, liked };
  } catch {
    return { disliked: [], liked: [] };
  }
}

/** Saves or clears (feedback null) one vote and returns the new lists. */
export function saveGuestVote(youtubeId: string, feedback: VideoFeedback | null): GuestVotes {
  const current = loadGuestVotes();
  const without = (ids: string[]) => ids.filter((id) => id !== youtubeId);
  const next: GuestVotes = { disliked: without(current.disliked), liked: without(current.liked) };
  if (feedback !== null && VIDEO_ID.test(youtubeId)) {
    next[feedback] = [...next[feedback], youtubeId].slice(-MAX_GUEST_VOTES);
  }
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(next));
    // Storage works again (say space was freed), so it's the copy to read from now on.
    inMemory = null;
  } catch {
    inMemory = next;
  }
  return next;
}

/** Forgets every guest vote on this browser. Called when someone signs in (see FeedPage). */
export function clearGuestVotes() {
  inMemory = null;
  try {
    localStorage.removeItem(STORAGE_KEY);
  } catch {
    // Blocked storage has nothing saved to remove.
  }
}

/** The votes as the feed's { youtubeId: choice } map. */
export function guestVotesById(votes: GuestVotes): Record<string, VideoFeedback> {
  const byId: Record<string, VideoFeedback> = {};
  votes.liked.forEach((id) => (byId[id] = 'liked'));
  votes.disliked.forEach((id) => (byId[id] = 'disliked'));
  return byId;
}

/** For tests: forget the in-memory copy. */
export function resetGuestVotesForTests() {
  inMemory = null;
}
