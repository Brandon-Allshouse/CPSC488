import { useEffect, useState } from 'react';
import { fetchDueQuestions, type DueQuestion } from '../api/missedQuestions';
import { reviewKey, reviewSlots } from '@/lib/reviewCards';

/** The most the backend sends at once (MissedQuestionRepository.MAX_DUE). */
export const MAX_DUE_PER_REQUEST = 20;

// The spots decided so far for one user. Spot k is a question, or null when nothing was due.
interface Decided {
  userId: number | null;
  slots: (DueQuestion | null)[];
}

/**
 * The missed questions for the feed's Review cards, one per spot (see lib/reviewCards). Each time
 * the loaded videos reach a new spot the due list is asked for again, so a question that came due
 * while scrolling shows up. Spots already decided never change, and a question already given a
 * spot is never picked again, so the same question doesn't come back twice in one visit. Guests
 * get nothing. Like Quick reads it's extra: if the list can't be loaded those spots stay empty.
 */
export function useFeedReview(userId: number | null, videoCount: number): (DueQuestion | null)[] {
  const [decided, setDecided] = useState<Decided>({ userId, slots: [] });
  // Another user's spots don't count (signing out or in starts again).
  const slots = decided.userId === userId ? decided.slots : [];
  const wanted = userId === null ? 0 : reviewSlots(videoCount);

  useEffect(() => {
    if (userId === null || slots.length >= wanted) return;
    const missing = wanted - slots.length;
    const shown = new Set(slots.flatMap((question) => (question ? [reviewKey(question)] : [])));
    // Questions already shown can still be due (scrolled past without answering), so ask for that
    // many more to be able to skip them.
    const limit = Math.min(MAX_DUE_PER_REQUEST, missing + shown.size);
    let cancelled = false;
    const fill = (questions: DueQuestion[]) => {
      if (cancelled) return;
      const fresh = questions.filter((question) => !shown.has(reviewKey(question)));
      const added = Array.from({ length: missing }, (_, i) => fresh[i] ?? null);
      setDecided({ userId, slots: [...slots, ...added] });
    };
    fetchDueQuestions(limit).then(fill, () => fill([]));
    return () => { cancelled = true; };
  }, [userId, wanted, slots.length]);

  return slots;
}
