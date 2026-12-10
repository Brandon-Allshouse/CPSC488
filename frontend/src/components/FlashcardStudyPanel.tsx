import { useEffect, useRef, useState } from 'react';
import { CalendarClock, Check, CircleAlert, Layers, Loader2, RotateCcw, Trophy, X } from 'lucide-react';
import { ApiError, HttpStatus, isSessionExpired } from '../api/client';
import { fetchDeck, removeFromDeck, reviewCard, type Deck, type DeckCard, type ReviewResult } from '../api/flashcards';
import FlipCard from './FlipCard';
import StatTile from './StatTile';
import { Alert } from '@/components/ui/alert';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { Card, CardContent, CardHeader } from '@/components/ui/card';
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table';

interface Props {
  onSessionExpired: () => void;
}

/** A due date for people: "Now" when it's due, else the day it comes back. */
export function dueLabel(card: Pick<DeckCard, 'due' | 'dueAt'>): string {
  return card.due ? 'Now' : new Date(card.dueAt).toLocaleDateString();
}

/**
 * The Flashcards tab on Your videos: a study session over the cards that are due (Leitner boxes,
 * scheduled by the server), then the whole deck with each card's box and next review. The parent
 * keys this by account id, so one person's deck is never shown to the next.
 */
export default function FlashcardStudyPanel({ onSessionExpired }: Props) {
  const [deck, setDeck] = useState<Deck | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [tries, setTries] = useState(0);
  // The due cards when the session started, in order. Reviewing one moves on to the next.
  const [queue, setQueue] = useState<number[]>([]);
  const [position, setPosition] = useState(0);
  const [flipped, setFlipped] = useState(false);
  const [tally, setTally] = useState({ gotIt: 0, stillLearning: 0 });
  const [sending, setSending] = useState(false);
  const [actionError, setActionError] = useState<string | null>(null);
  const pending = useRef(false);
  const mounted = useRef(true);
  const studyHeading = useRef<HTMLHeadingElement>(null);

  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; };
  }, []);

  // Loads the deck and starts a session over the cards due now. `cancelled` drops a replaced load.
  useEffect(() => {
    let cancelled = false;
    setLoading(true);
    setError(null);
    fetchDeck()
      .then((loaded) => {
        if (cancelled) return;
        setDeck(loaded);
        setQueue(loaded.cards.filter((card) => card.due).map((card) => card.id));
        setPosition(0);
        setFlipped(false);
        setTally({ gotIt: 0, stillLearning: 0 });
      })
      .catch((failure: unknown) => {
        if (cancelled) return;
        if (isSessionExpired(failure)) onSessionExpired();
        else setError(failure instanceof Error ? failure.message : 'Could not load your flashcards.');
      })
      .finally(() => { if (!cancelled) setLoading(false); });
    return () => { cancelled = true; };
  }, [tries]);

  const cards = deck?.cards ?? [];
  const current = cards.find((card) => card.id === queue[position]);
  const dueNow = cards.filter((card) => card.due).length;
  const mastered = cards.filter((card) => card.box === 5).length;
  const nextDue = cards.filter((card) => !card.due).map((card) => card.dueAt).sort()[0] ?? null;

  // Replaces one card in the deck, leaving the others as they are.
  function updateCard(id: number, change: Partial<DeckCard>) {
    setDeck((value) => value && { ...value, cards: value.cards.map((card) => (card.id === id ? { ...card, ...change } : card)) });
  }

  // Moves the session on to the next due card, front side up, and keeps focus in the study area.
  function advance() {
    setPosition((value) => value + 1);
    setFlipped(false);
    studyHeading.current?.focus({ preventScroll: true });
  }

  // Sends "Got it" or "Still learning" for the card on screen. One at a time.
  async function review(card: DeckCard, result: ReviewResult) {
    if (pending.current) return;
    pending.current = true;
    setSending(true);
    setActionError(null);
    try {
      const next = await reviewCard(card.id, result);
      if (!mounted.current) return;
      updateCard(card.id, { box: next.box, dueAt: next.dueAt, due: false });
      setTally((value) => (result === 'got_it' ? { ...value, gotIt: value.gotIt + 1 } : { ...value, stillLearning: value.stillLearning + 1 }));
      advance();
    } catch (failure) {
      if (!mounted.current) return;
      if (isSessionExpired(failure)) onSessionExpired();
      else if (failure instanceof ApiError && (failure.status === HttpStatus.NotFound || failure.status === 409)) {
        // Reviewed or removed in another tab: skip it.
        updateCard(card.id, { due: false });
        advance();
      } else {
        setActionError(failure instanceof Error ? failure.message : "Couldn't save your answer. Try again.");
      }
    } finally {
      pending.current = false;
      if (mounted.current) setSending(false);
    }
  }

  // Takes a card out of the deck (and out of this session).
  async function remove(card: DeckCard) {
    if (pending.current) return;
    pending.current = true;
    setSending(true);
    setActionError(null);
    try {
      await removeFromDeck(card.id);
      dropCard(card.id);
    } catch (failure) {
      if (!mounted.current) return;
      if (isSessionExpired(failure)) onSessionExpired();
      else if (failure instanceof ApiError && failure.status === HttpStatus.NotFound) dropCard(card.id);
      else setActionError(failure instanceof Error ? failure.message : "Couldn't remove the card. Try again.");
    } finally {
      pending.current = false;
      if (mounted.current) setSending(false);
    }
  }

  // Forgets a card on screen. Taking it out of the session queue keeps the position on the same next card.
  function dropCard(id: number) {
    if (!mounted.current) return;
    const at = queue.indexOf(id);
    if (at >= 0) {
      setQueue((value) => value.filter((item) => item !== id));
      if (at < position) setPosition((value) => value - 1);
      if (at === position) setFlipped(false);
    }
    setDeck((value) => value && { ...value, total: value.total - 1, cards: value.cards.filter((card) => card.id !== id) });
  }

  // The study area: the card on screen, or what's next when nothing is due.
  function renderSession() {
    if (cards.length === 0) {
      return (
        <p className="rounded-xl border p-6 text-sm text-muted-foreground">
          No flashcards yet. Flip a Flashcards card in your feed and mark it Got it or Still learning, and it shows up here.
        </p>
      );
    }
    if (!current) {
      const reviewed = tally.gotIt + tally.stillLearning;
      return (
        <div className="flex flex-col gap-2 rounded-xl border p-6 text-sm" role="status">
          <p className="flex items-center gap-2 font-medium">
            <Check aria-hidden="true" className="size-4 text-success" />
            {reviewed > 0 ? 'Done for now.' : 'Nothing is due right now.'}
          </p>
          {reviewed > 0 && (
            <p className="text-muted-foreground">
              You reviewed {reviewed} {reviewed === 1 ? 'card' : 'cards'}: {tally.gotIt} got it, {tally.stillLearning} still learning.
            </p>
          )}
          {nextDue && <p className="text-muted-foreground">Next review: <time dateTime={nextDue}>{new Date(nextDue).toLocaleDateString()}</time>.</p>}
        </div>
      );
    }
    return (
      <div className="flex flex-col gap-3">
        <p className="text-xs text-muted-foreground" aria-live="polite">
          Card {position + 1} of {queue.length} · box {current.box} of 5 · {current.topicName}, from {current.sourceName}
        </p>
        <FlipCard
          front={current.front}
          back={current.back}
          flipped={flipped}
          onFlip={() => setFlipped((value) => !value)}
          label={`Card ${position + 1} of ${queue.length}`}
        />
        <div className="flex flex-wrap items-center gap-2">
          {flipped ? (
            <>
              <Button size="sm" disabled={sending} onClick={() => void review(current, 'got_it')}>
                <Check aria-hidden="true" />
                Got it
              </Button>
              <Button size="sm" variant="outline" disabled={sending} onClick={() => void review(current, 'still_learning')}>
                <RotateCcw aria-hidden="true" />
                Still learning
              </Button>
            </>
          ) : (
            <p className="text-sm text-muted-foreground">Think of the answer, then flip the card (Space or Enter).</p>
          )}
          {sending && <Loader2 aria-label="Saving" className="size-4 animate-spin" />}
        </div>
      </div>
    );
  }

  return (
    <section aria-label="My flashcards" className="flashcard-study space-y-4">
      <p className="text-sm text-muted-foreground">
        Cards you marked in the feed. &quot;Got it&quot; moves a card up a box and it comes back later (1, 2, 4, 8, then 16 days).
        &quot;Still learning&quot; sends it back to box 1, due again tomorrow.
      </p>
      {error && (
        <Alert role="alert" variant="destructive">
          <CircleAlert aria-hidden="true" />
          <span>{error}</span>
          <Button variant="outline" size="sm" disabled={loading} onClick={() => setTries((value) => value + 1)}>
            <RotateCcw aria-hidden="true" />Try again
          </Button>
        </Alert>
      )}
      {loading && (
        <p role="status" className="flex items-center gap-2 text-sm">
          <Loader2 aria-hidden="true" className="size-4 animate-spin" />Loading your flashcards...
        </p>
      )}
      {!loading && deck && (
        <>
          <div className="grid grid-cols-2 gap-3 lg:grid-cols-4" aria-label="Flashcard totals">
            <StatTile icon={<CalendarClock />} label="Due now" value={dueNow} hint={dueNow === 1 ? 'card' : 'cards'} />
            <StatTile icon={<Layers />} label="In your deck" value={deck.total} hint={`of ${deck.max}`} />
            <StatTile icon={<Trophy />} label="In box 5" value={mastered} hint="reviewed every 16 days" />
            <StatTile icon={<Check />} label="Reviewed now" value={tally.gotIt + tally.stillLearning} hint="this session" />
          </div>
          {actionError && <p role="alert" className="text-sm text-destructive">{actionError}</p>}
          <Card>
            <CardHeader className="flex-row items-center gap-2">
              <Layers aria-hidden="true" className="size-5 text-primary" />
              <h2 ref={studyHeading} tabIndex={-1} className="text-lg outline-none">Study</h2>
              {queue.length > 0 && <Badge variant="secondary" className="ml-auto">{Math.min(position, queue.length)} / {queue.length}</Badge>}
            </CardHeader>
            <CardContent>{renderSession()}</CardContent>
          </Card>
          {cards.length > 0 && (
            <Card>
              <CardHeader className="flex-row items-center gap-2">
                <h2 className="text-lg">All cards</h2>
                <Badge variant="secondary" className="ml-auto">{deck.total}</Badge>
              </CardHeader>
              <CardContent>
                <Table className="flashcard-deck-table">
                  <TableHeader>
                    <TableRow>
                      <TableHead scope="col">Front</TableHead>
                      <TableHead scope="col">Box</TableHead>
                      <TableHead scope="col">Next review</TableHead>
                      <TableHead scope="col">From</TableHead>
                      <TableHead scope="col" className="w-12"><span className="sr-only">Actions</span></TableHead>
                    </TableRow>
                  </TableHeader>
                  <TableBody>
                    {/* Fronts came from the LLM and titles from wikis and papers: plain JSX text only. */}
                    {cards.map((card) => (
                      <TableRow key={card.id}>
                        <TableCell className="max-w-64 font-medium break-words whitespace-normal">{card.front}</TableCell>
                        <TableCell>{card.box}</TableCell>
                        <TableCell>{dueLabel(card)}</TableCell>
                        <TableCell className="max-w-64 truncate text-muted-foreground">{card.title} ({card.sourceName})</TableCell>
                        <TableCell className="text-right">
                          <Button
                            variant="ghost"
                            size="icon"
                            aria-label={`Remove the card "${card.front}" from My flashcards`}
                            disabled={sending}
                            onClick={() => void remove(card)}
                          >
                            <X aria-hidden="true" />
                          </Button>
                        </TableCell>
                      </TableRow>
                    ))}
                  </TableBody>
                </Table>
              </CardContent>
            </Card>
          )}
        </>
      )}
    </section>
  );
}
