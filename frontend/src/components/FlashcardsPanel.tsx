import { useEffect, useRef, useState } from 'react';
import { Check, ChevronLeft, ChevronRight, Layers, Loader2, Plus, RotateCcw } from 'lucide-react';
import { ApiError, HttpStatus, isSessionExpired, messageFromServer } from '../api/client';
import {
  addToDeck,
  fetchReadingFlashcards,
  fetchVideoFlashcards,
  type Flashcard,
  type FlashcardSet,
  type FlashcardSource,
} from '../api/flashcards';
import FlipCard from './FlipCard';

/** What the cards are written from: a video in the feed, or a Quick read (by its reading id). */
export type FlashcardsFor = { kind: 'video'; youtubeId: string } | { kind: 'reading'; readingId: number };

// Polling while a set is written: the same schedule as the summary (StudyBox), since both wait on
// the same model. A set takes about as long as a summary.
export const FLASHCARDS_POLL_MS = 2000;
export const FLASHCARDS_SLOW_AFTER_MS = 30 * 1000;
export const FLASHCARDS_SLOW_POLL_MS = 5000;
export const FLASHCARDS_GIVE_UP_MS = 3 * 60 * 1000;

type State =
  | { kind: 'idle' }
  | { kind: 'working' }
  | { kind: 'ready'; title: string; source: FlashcardSource; cards: Flashcard[]; signedIn: boolean }
  | { kind: 'busy' | 'unavailable' | 'slow' }
  | { kind: 'error'; message?: string };

const MESSAGES: Record<'busy' | 'unavailable' | 'slow' | 'error', string> = {
  busy: 'Lots of flashcards are being written right now. Try again in a minute.',
  unavailable: "The flashcard writer isn't running right now. Try again later.",
  slow: 'This one is taking longer than usual. Try again in a minute.',
  error: "Couldn't load the flashcards. Check your connection and try again.",
};

const FROM: Record<FlashcardSource, string> = {
  transcript: 'Written by AI from what the video says (its captions), so it can get things wrong.',
  description: "Written by AI from the video's title and description, so it can get things wrong.",
  reading: 'Written by AI from this reading, so it can get things wrong.',
};

interface Props {
  source: FlashcardsFor;
}

/**
 * The "Flashcards" section under a video's summary and on a Quick read: 6 to 10 cards the backend's
 * LLM wrote, one at a time, to flip through. Nothing is asked for until "Show flashcards" is
 * pressed, so scrolling the feed never queues work. Signed-in users can add one card or the whole
 * set to My flashcards; guests can read and flip them.
 */
export default function FlashcardsPanel({ source }: Props) {
  const [state, setState] = useState<State>({ kind: 'idle' });
  const [index, setIndex] = useState(0);
  const [flipped, setFlipped] = useState(false);
  const [saving, setSaving] = useState(false);
  const [note, setNote] = useState<{ error: boolean; text: string } | null>(null);
  const run = useRef(0);
  const pollTimer = useRef<ReturnType<typeof setTimeout>>(undefined);
  const savingRef = useRef(false);
  const mounted = useRef(true);
  const label = source.kind === 'video' ? 'video' : 'reading';

  // Stops polling (and drops late answers) when the card goes away.
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
      run.current += 1;
      clearTimeout(pollTimer.current);
    };
  }, []);

  // Asks for the set and keeps asking while it's written, on the same schedule as summaries.
  // `notice` is shown while it loads, e.g. why the cards are being loaded again.
  async function load(notice: { error: boolean; text: string } | null = null) {
    const id = ++run.current;
    const started = Date.now();
    setState({ kind: 'working' });
    setNote(notice);
    while (id === run.current) {
      let set: FlashcardSet;
      try {
        set = source.kind === 'video' ? await fetchVideoFlashcards(source.youtubeId) : await fetchReadingFlashcards(source.readingId);
      } catch (err) {
        if (id === run.current) setState({ kind: 'error', message: messageFromServer(err) });
        return;
      }
      if (id !== run.current) return;
      if (set.status === 'ready') {
        setState({ kind: 'ready', title: set.title, source: set.source, cards: set.cards, signedIn: set.signedIn });
        setIndex(0);
        setFlipped(false);
        return;
      }
      if (set.status !== 'pending') {
        setState({ kind: set.status });
        return;
      }
      if (Date.now() - started >= FLASHCARDS_GIVE_UP_MS) {
        setState({ kind: 'slow' });
        return;
      }
      const wait = Date.now() - started < FLASHCARDS_SLOW_AFTER_MS ? FLASHCARDS_POLL_MS : FLASHCARDS_SLOW_POLL_MS;
      await new Promise((resolve) => {
        pollTimer.current = setTimeout(resolve, wait);
      });
    }
  }

  // Adds cards to My flashcards and marks them saved. One request at a time.
  async function save(cards: Flashcard[]) {
    if (savingRef.current || state.kind !== 'ready' || cards.length === 0) return;
    savingRef.current = true;
    setSaving(true);
    setNote(null);
    try {
      const result = await addToDeck(cards.map((card) => card.id));
      if (!mounted.current) return;
      const ids = new Set(cards.map((card) => card.id));
      setState((current) => current.kind === 'ready'
        ? { ...current, cards: current.cards.map((card) => (ids.has(card.id) ? { ...card, saved: true } : card)) }
        : current);
      const what = cards.length === 1 ? 'Card added' : `${result.added} ${result.added === 1 ? 'card' : 'cards'} added`;
      setNote({ error: false, text: `${what} to My flashcards (${result.total} in all).` });
    } catch (err) {
      if (!mounted.current) return;
      if (isSessionExpired(err)) {
        setNote({ error: true, text: 'Your session ended. Log in again to save cards.' });
      } else if (err instanceof ApiError && err.status === HttpStatus.NotFound) {
        // An admin had this set written again while it was open: show the new one.
        void load({ error: true, text: 'These cards were replaced. Loading the new ones.' });
      } else {
        setNote({ error: true, text: messageFromServer(err) ?? "Couldn't add the cards. Try again." });
      }
    } finally {
      savingRef.current = false;
      if (mounted.current) setSaving(false);
    }
  }

  // Moves to another card, front side up.
  function go(to: number) {
    setIndex(to);
    setFlipped(false);
  }

  const button =
    'inline-flex cursor-pointer items-center gap-1.5 rounded-md border bg-card px-3 py-1.5 text-xs font-medium transition-colors duration-150 hover:bg-accent disabled:cursor-default disabled:opacity-60';

  return (
    <section className="flashcards-panel flex flex-col gap-3" aria-label={`Flashcards for this ${label}`}>
      {state.kind === 'idle' && (
        <div className="flex flex-wrap items-center justify-between gap-2">
          <p className="flex items-center gap-2 text-muted-foreground">
            <Layers aria-hidden="true" className="size-4 text-primary" />
            Flashcards on the key terms in this {label}.
          </p>
          <button type="button" className={`flashcards-start ${button}`} onClick={() => void load()}>
            Show flashcards
          </button>
        </div>
      )}

      {state.kind === 'working' && (
        <p className="flex items-center gap-2 text-muted-foreground" role="status">
          <Loader2 aria-hidden="true" className="size-4 animate-spin" />
          Writing flashcards. This usually takes under a minute.
        </p>
      )}

      {(state.kind === 'busy' || state.kind === 'unavailable' || state.kind === 'slow' || state.kind === 'error') && (
        <div className="flex flex-wrap items-center justify-between gap-2">
          <p className="text-muted-foreground" role="status">
            {state.kind === 'error' ? (state.message ?? MESSAGES.error) : MESSAGES[state.kind]}
          </p>
          <button type="button" className={button} onClick={() => void load()}>
            <RotateCcw aria-hidden="true" className="size-3.5" />
            Try again
          </button>
        </div>
      )}

      {state.kind === 'ready' && (
        <ReadyCards
          state={state}
          index={index}
          flipped={flipped}
          saving={saving}
          buttonClass={button}
          onFlip={() => setFlipped((value) => !value)}
          onGo={go}
          onSave={(cards) => void save(cards)}
        />
      )}

      {note && (
        <p className={note.error ? 'text-destructive' : 'text-muted-foreground'} role={note.error ? 'alert' : 'status'}>
          {note.text}
        </p>
      )}
    </section>
  );
}

// The set once it's written: one card at a time, with previous/next and the add buttons.
function ReadyCards({
  state,
  index,
  flipped,
  saving,
  buttonClass,
  onFlip,
  onGo,
  onSave,
}: {
  state: Extract<State, { kind: 'ready' }>;
  index: number;
  flipped: boolean;
  saving: boolean;
  buttonClass: string;
  onFlip: () => void;
  onGo: (to: number) => void;
  onSave: (cards: Flashcard[]) => void;
}) {
  const card = state.cards[index];
  const unsaved = state.cards.filter((item) => !item.saved);
  const position = `Card ${index + 1} of ${state.cards.length}`;
  return (
    <>
      <FlipCard front={card.front} back={card.back} flipped={flipped} onFlip={onFlip} label={position} />
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-1">
          <button type="button" className={buttonClass} aria-label="Previous card" disabled={index === 0} onClick={() => onGo(index - 1)}>
            <ChevronLeft aria-hidden="true" className="size-3.5" />
          </button>
          <span className="flashcards-position px-1 text-xs text-muted-foreground" aria-live="polite">
            {position}
          </span>
          <button
            type="button"
            className={buttonClass}
            aria-label="Next card"
            disabled={index === state.cards.length - 1}
            onClick={() => onGo(index + 1)}
          >
            <ChevronRight aria-hidden="true" className="size-3.5" />
          </button>
        </div>
        {state.signedIn ? (
          <div className="flex flex-wrap items-center gap-1">
            <button
              type="button"
              className={buttonClass}
              disabled={saving || card.saved}
              aria-label={card.saved ? 'This card is in My flashcards' : 'Add this card to My flashcards'}
              onClick={() => onSave([card])}
            >
              {card.saved ? <Check aria-hidden="true" className="size-3.5 text-success" /> : <Plus aria-hidden="true" className="size-3.5" />}
              {card.saved ? 'Added' : 'Add card'}
            </button>
            <button type="button" className={`flashcards-add-all ${buttonClass}`} disabled={saving || unsaved.length === 0} onClick={() => onSave(unsaved)}>
              {saving ? <Loader2 aria-hidden="true" className="size-3.5 animate-spin" /> : <Plus aria-hidden="true" className="size-3.5" />}
              {unsaved.length === 0 ? 'All in My flashcards' : 'Add all to my flashcards'}
            </button>
          </div>
        ) : (
          <p className="text-xs text-muted-foreground">Log in to save cards to My flashcards.</p>
        )}
      </div>
      <p className="text-xs text-muted-foreground">{FROM[state.source]}</p>
    </>
  );
}
