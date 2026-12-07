import { memo, useRef, useState } from 'react';
import { Check, ChevronLeft, ChevronRight, ExternalLink, Layers, Loader2, Plus } from 'lucide-react';
import { ApiError, HttpStatus, isSessionExpired, messageFromServer } from '../api/client';
import { addToDeck, type FeedFlashcard } from '../api/flashcards';
import CommonsPicture from './CommonsPicture';
import FlipCard from './FlipCard';

interface Props {
  /** A few cards (CARDS_PER_GROUP in lib/feedItems), already shuffled by the backend. */
  cards: FeedFlashcard[];
  /** Whether the caller can save cards; guests can still flip them. */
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
 * reads, one at a time. Flip with a click, Space or Enter. Signed-in users can add a card to My
 * flashcards; guests are asked to log in. As tall as a video card, so scrolling and snapping work
 * the same.
 */
function FlashcardFeedCard({ cards, signedIn }: Props) {
  const [index, setIndex] = useState(0);
  const [flipped, setFlipped] = useState(false);
  const [saved, setSaved] = useState<Set<number>>(() => new Set(cards.filter((card) => card.saved).map((card) => card.id)));
  const [saving, setSaving] = useState(false);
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

  // Adds the card on screen to My flashcards. One request at a time.
  async function save() {
    if (pending.current || saved.has(card.id)) return;
    pending.current = true;
    setSaving(true);
    setNote(null);
    try {
      const result = await addToDeck([card.id]);
      setSaved((current) => new Set(current).add(card.id));
      setNote({ error: false, text: `Added to My flashcards (${result.total} in all).` });
    } catch (err) {
      if (isSessionExpired(err)) {
        setNote({ error: true, text: 'Your session ended. Log in again to save cards.' });
      } else if (err instanceof ApiError && err.status === HttpStatus.NotFound) {
        setNote({ error: true, text: 'This card was replaced. Scroll on for more.' });
      } else {
        setNote({ error: true, text: messageFromServer(err) ?? "Couldn't add the card. Try again." });
      }
    } finally {
      pending.current = false;
      setSaving(false);
    }
  }

  const button =
    'inline-flex cursor-pointer items-center gap-1.5 rounded-md border bg-card px-3 py-1.5 text-xs font-medium transition-colors duration-150 hover:bg-accent disabled:cursor-default disabled:opacity-60';
  const isSaved = saved.has(card.id);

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
          {signedIn ? (
            <button
              type="button"
              className={button}
              disabled={saving || isSaved}
              aria-label={isSaved ? 'This card is in My flashcards' : 'Add this card to My flashcards'}
              onClick={() => void save()}
            >
              {saving ? (
                <Loader2 aria-hidden="true" className="size-3.5 animate-spin" />
              ) : isSaved ? (
                <Check aria-hidden="true" className="size-3.5 text-success" />
              ) : (
                <Plus aria-hidden="true" className="size-3.5" />
              )}
              {isSaved ? 'In My flashcards' : 'Add to My flashcards'}
            </button>
          ) : (
            <p className="text-xs text-muted-foreground">Log in to save cards to My flashcards.</p>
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
