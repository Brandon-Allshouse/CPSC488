// Tells the daily goal ring that something that might count just happened (a quiz answer, a Review
// retry, a checkpoint answer or a flashcard review), so it can ask the server for the new count.
// The count itself always comes from the server; this is only a nudge to refresh.

const EVENT = 'brainfeed:learning-action';

/** Called by the API functions after the server has accepted an answer or review. */
export function notifyLearningAction(): void {
  // The API tests run without a browser window.
  if (typeof window !== 'undefined') window.dispatchEvent(new Event(EVENT));
}

/** Calls `listener` after each learning action. Returns a function that stops listening. */
export function onLearningAction(listener: () => void): () => void {
  window.addEventListener(EVENT, listener);
  return () => window.removeEventListener(EVENT, listener);
}
