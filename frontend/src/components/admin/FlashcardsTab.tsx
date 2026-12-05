import { useEffect, useState, type FormEvent } from 'react';
import { CircleAlert, Layers, RotateCcw } from 'lucide-react';
import { isSessionExpired } from '../../api/client';
import { fetchAdminFlashcardSets, rewriteFlashcardSet, type AdminFlashcardSet } from '../../api/flashcards';
import { Alert } from '@/components/ui/alert';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { AdminSection, BanReasonForm, emptyText, SearchForm } from './AdminParts';
import { formatDate } from './adminLabels';

interface Props {
  onSessionExpired: () => void;
}

const FROM: Record<AdminFlashcardSet['source'], string> = {
  transcript: "the video's captions",
  description: "the video's title and description",
  reading: 'a Quick read',
};

/**
 * The Flashcards tab: the newest flashcard sets with every card, searchable by title. Rewrite
 * deletes a bad set (and everyone's saved copies of its cards) so the AI writes a new one the next
 * time its video or Quick read is opened. Cards came from the LLM and titles from YouTube or
 * Wikipedia: plain JSX text only.
 */
export default function FlashcardsTab({ onSessionExpired }: Props) {
  const [sets, setSets] = useState<AdminFlashcardSet[]>([]);
  const [loaded, setLoaded] = useState(false);
  const [search, setSearch] = useState('');
  const [query, setQuery] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  const [pending, setPending] = useState<number | null>(null);
  const [tries, setTries] = useState(0);

  // Loads the list for the submitted search. `cancelled` drops an answer a newer search replaced.
  useEffect(() => {
    let cancelled = false;
    setError(null);
    fetchAdminFlashcardSets(query)
      .then((found) => {
        if (!cancelled) setSets(found);
      })
      .catch((failure: unknown) => {
        if (cancelled) return;
        if (isSessionExpired(failure)) onSessionExpired();
        else setError(failure instanceof Error ? failure.message : 'Could not load the flashcard sets.');
      })
      .finally(() => { if (!cancelled) setLoaded(true); });
    return () => { cancelled = true; };
  }, [query, tries]);

  function submit(e: FormEvent) {
    e.preventDefault();
    setQuery(search);
    setTries((value) => value + 1);
  }

  // Rewrites one set after its reason is given, then takes it off the list.
  async function rewrite(set: AdminFlashcardSet, reason: string) {
    setError(null);
    setMessage(null);
    try {
      await rewriteFlashcardSet(set.id, reason);
      setSets((current) => current.filter((item) => item.id !== set.id));
      setPending(null);
      setMessage(`The flashcards for "${set.title}" will be written again the next time someone opens them.`);
    } catch (failure) {
      if (isSessionExpired(failure)) onSessionExpired();
      else setError(failure instanceof Error ? failure.message : "Couldn't rewrite the flashcards. Try again.");
    }
  }

  return (
    <AdminSection
      id="admin-flashcards"
      title="Flashcards"
      icon={<Layers />}
      description="The newest flashcard sets the AI wrote. Rewrite deletes a bad set, and the copies people saved, so the AI writes a new one the next time its video or Quick read is opened."
    >
      <SearchForm label="Search flashcard sets by title" placeholder="Search by title" value={search} onChange={setSearch} onSubmit={submit} />
      {error && (
        <Alert role="alert" variant="destructive">
          <CircleAlert aria-hidden="true" />
          <span>{error}</span>
          <Button variant="outline" size="sm" onClick={() => setTries((value) => value + 1)}>
            <RotateCcw aria-hidden="true" />Try again
          </Button>
        </Alert>
      )}
      {message && <p role="status" className="text-sm text-primary">{message}</p>}
      <div className="admin-flashcard-list flex max-h-[40rem] flex-col gap-3 overflow-y-auto pr-1">
        {sets.length === 0 && (
          <p className="py-4 text-center text-sm text-muted-foreground">{emptyText(loaded, 'No flashcard sets.')}</p>
        )}
        {sets.map((set) => (
          <article key={set.id} aria-label={set.title} className="admin-flashcard-set flex flex-col gap-3 rounded-lg border p-4">
            <div className="flex flex-wrap items-start justify-between gap-2">
              <div className="flex flex-col gap-1">
                <p className="font-medium">{set.title}</p>
                <p className="text-xs text-muted-foreground">
                  {`Written ${formatDate(set.createdAt)} from ${FROM[set.source]} by ${set.model}`}
                  {set.youtubeId && <> · <span className="font-mono">{set.youtubeId}</span></>}
                </p>
                <div className="flex flex-wrap gap-1">
                  <Badge variant="outline">{`${set.cards.length} cards`}</Badge>
                  <Badge variant="outline">{`Saved by ${set.savedBy}`}</Badge>
                </div>
              </div>
              {pending === set.id ? (
                <BanReasonForm verb="rewriteCards" label={set.title} onCancel={() => setPending(null)} onConfirm={(reason) => rewrite(set, reason)} />
              ) : (
                <Button size="sm" variant="destructive-outline" aria-label={`Rewrite the flashcards for ${set.title}`} onClick={() => setPending(set.id)}>
                  Rewrite
                </Button>
              )}
            </div>
            <dl className="grid gap-x-4 gap-y-1 text-sm sm:grid-cols-[minmax(0,1fr)_minmax(0,2fr)]">
              {set.cards.map((card) => (
                <div key={card.id} className="contents">
                  <dt className="font-medium break-words">{card.front}</dt>
                  <dd className="break-words text-muted-foreground">{card.back}</dd>
                </div>
              ))}
            </dl>
          </article>
        ))}
      </div>
    </AdminSection>
  );
}
