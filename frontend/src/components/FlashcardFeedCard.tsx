import { memo, useRef, useState } from 'react';
import { Check, ChevronLeft, ChevronRight, ExternalLink, Layers, Loader2, RotateCcw } from 'lucide-react';
import { ApiError, HttpStatus, isSessionExpired, messageFromServer } from '../api/client';
import { addToDeck, reviewCard, type FeedFlashcard, type ReviewResult } from '../api/flashcards';
import CommonsPicture from './CommonsPicture';
import FlipCard from './FlipCard';

interface Props {
  /** A few cards (CARDS_PER_GROUP in lib/feedItems), already shuffled by the backend. */
  cards: FeedFlashcard[];
  /** Whether the caller can mark cards; guests can still flip them. */
  signedIn: boolean;
}

/** The card's element id. Card ids are numbers, so it's always a safe id. */
export function flashcardCardId(cards: FeedFlashcard[]) {
  return `flashcards-${cards[0]?.id ?? 0}`;
}

/**
 * The credit each source's license asks for, like the Quick read cards: the wikis are CC BY-SA
 * (credit the site, link the license, say the text was changed), arXiv abstracts CC0, and an
 * OpenAlex work's abstract has its own license (named on the card).
 */
function Credit({ card }: { card: FeedFlashcard }) {
  return (
    <p>
      Written by AI from{' '}
      <a href={card.url} target="_blank" rel="noopener noreferrer" className="underline underline-offset-2 hover:text-foreground">
        {card.title}
        <ExternalLink aria-hidden="true" className="ml-0.5 inline size-3" />
        <span className="sr-only"> (opens in a new tab)</span>
      </a>{' '}
      on {card.sourceName}, which is shared under{' '}
      <a href={card.licenseUrl} target="_blank" rel="noopener noreferrer license" className="underline underline-offset-2 hover:text-foreground">
        {card.license}
      </a>
      . It can get things wrong.
    </p>
  );
}

/**
 * A Flashcards card in the feed: a few cards about the picked topics, written by AI from Quick
 * reads, one at a time. Flip with a click, Space or Enter. Once a card is flipped, signed-in users
 * mark it "Got it" or "Still learning" right here: that puts it in My flashcards (if it isn't
 * already) and counts as its first Leitner review, so there's no separate "add" step. Guests are
 * asked to log in. As tall as a video card, so scrolling and snapping work the same.
 */
function FlashcardFeedCard({ cards, signedIn }: Props) {
  const [index, setIndex] = useState(0);
  const [flipped, setFlipped] = useState(false);
  const [saved, setSaved] = useState<Set<number>>(() => new Set(cards.filter((card) => card.saved).map((card) => card.id)));
  // Cards marked here, so their buttons don't come back while the card is on screen.
  const [marked, setMarked] = useState<Set<number>>(() => new Set());
  const [sending, setSending] = useState(false);
  const [note, setNote] = useState<{ error: boolean; text: string } | null>(null);
  const pending = useRef(false);
  const card = cards[index];
  const titleId = `${flashcardCardId(cards)}-title`;
  const position = `Card ${index + 1} of ${cards.length}`;
  if (!card) return null;

  // Moves to another card, front side up.
  function go(to: number) {
    setIndex(to);
    setFlipped(false);
    setNote(null);
  }

  // Marks the card on screen. A card that isn't in My flashcards yet is added first (a new card is
  // due right away), then reviewed; the server works out the box and the next date. One at a time.
  async function mark(result: ReviewResult) {
    if (pending.current || marked.has(card.id)) return;
    pending.current = true;
    setSending(true);
    setNote(null);
    try {
      if (!saved.has(card.id)) {
        await addToDeck([card.id]);
        setSaved((current) => new Set(current).add(card.id));
      }
      const reviewed = await reviewCard(card.id, result);
      setMarked((current) => new Set(current).add(card.id));
      const when = new Date(reviewed.dueAt).toLocaleDateString();
      setNote({
        error: false,
        text: result === 'got_it'
          ? `Got it. Box ${reviewed.box} of 5, back in My flashcards on ${when}.`
          : `Still learning. Back to box 1, due again on ${when}.`,
      });
    } catch (err) {
      if (isSessionExpired(err)) {
        setNote({ error: true, text: 'Your session ended. Log in again to mark cards.' });
      } else if (err instanceof ApiError && err.status === HttpStatus.NotFound) {
        setNote({ error: true, text: 'This card was replaced. Scroll on for more.' });
      } else if (err instanceof ApiError && err.status === HttpStatus.Conflict && saved.has(card.id)) {
        // Already in the deck and reviewed, so not due yet: nothing changed.
        setMarked((current) => new Set(current).add(card.id));
        setNote({ error: false, text: 'Already in My flashcards. It comes back there when it is due.' });
      } else {
        setNote({ error: true, text: messageFromServer(err) ?? "Couldn't save that. Try again." });
      }
    } finally {
      pending.current = false;
      setSending(false);
    }
  }

  const button =
    'inline-flex cursor-pointer items-center gap-1.5 rounded-md border bg-card px-3 py-1.5 text-xs font-medium transition-colors duration-150 hover:bg-accent disabled:cursor-default disabled:opacity-60';
  const isMarked = marked.has(card.id);

  return (
    <article
      id={flashcardCardId(cards)}
      aria-labelledby={titleId}
      className="video-card flashcard-feed-card mx-auto flex h-full w-full max-w-3xl shrink-0 flex-col justify-center gap-4 px-4 py-4 sm:px-6"
    >
      <section className="flex max-h-full flex-col gap-4 overflow-y-auto rounded-xl border bg-card p-6 shadow-2xl sm:p-8">
        <div className="flex flex-wrap items-center gap-2 text-sm text-muted-foreground">
          <span className="flex items-center gap-1.5 rounded-full bg-primary-soft px-2.5 py-0.5 font-medium text-primary">
            <Layers aria-hidden="true" className="size-4" />
            <span id={titleId}>Flashcards</span>
          </span>
          {/* Topic names come from our catalog or users; card text from the LLM: plain JSX text only. */}
          <span className="rounded-full border bg-secondary px-2.5 py-0.5 text-xs font-medium text-secondary-foreground">{card.topicName}</span>
          <span className="ml-auto text-xs" aria-live="polite">{position}</span>
        </div>
        {/* the Quick read's picture, small, so the card isn't only text; key: a new card, a fresh try */}
        {card.image && <CommonsPicture key={card.id} image={card.image} alt={card.title} size="small" />}
        <FlipCard front={card.front} back={card.back} flipped={flipped} onFlip={() => setFlipped((value) => !value)} label={position} />
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex items-center gap-1">
            <button type="button" className={button} aria-label="Previous card" disabled={index === 0} onClick={() => go(index - 1)}>
              <ChevronLeft aria-hidden="true" className="size-3.5" />
            </button>
            <button type="button" className={button} aria-label="Next card" disabled={index === cards.length - 1} onClick={() => go(index + 1)}>
              <ChevronRight aria-hidden="true" className="size-3.5" />
            </button>
          </div>
          {!signedIn ? (
            <p className="text-xs text-muted-foreground">Log in to keep track of the cards you know.</p>
          ) : isMarked ? (
            <p className="flex items-center gap-1.5 text-xs text-muted-foreground">
              <Check aria-hidden="true" className="size-3.5 text-success" />
              In My flashcards
            </p>
          ) : flipped ? (
            <div className="flex items-center gap-1">
              <button type="button" className={button} disabled={sending} onClick={() => void mark('got_it')}>
                {sending ? <Loader2 aria-hidden="true" className="size-3.5 animate-spin" /> : <Check aria-hidden="true" className="size-3.5 text-success" />}
                Got it
              </button>
              <button type="button" className={button} disabled={sending} onClick={() => void mark('still_learning')}>
                <RotateCcw aria-hidden="true" className="size-3.5" />
                Still learning
              </button>
            </div>
          ) : (
            <p className="text-xs text-muted-foreground">Think of the answer, then flip the card.</p>
          )}
        </div>
        {note && (
          <p className={note.error ? 'text-sm text-destructive' : 'text-sm text-muted-foreground'} role={note.error ? 'alert' : 'status'}>
            {note.text}
          </p>
        )}
        <footer className="border-t pt-4 text-xs text-muted-foreground">
          <Credit card={card} />
        </footer>
      </section>
    </article>
  );
}

export default memo(FlashcardFeedCard);
