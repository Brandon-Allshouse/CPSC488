import { useEffect, useState, type FormEvent } from 'react';
import { CircleAlert, CircleHelp, RotateCcw } from 'lucide-react';
import { isSessionExpired } from '../../api/client';
import { fetchAdminQuickCheckSets, rewriteQuickCheckSet, type AdminQuickCheckSet } from '../../api/quickChecks';
import { Alert } from '@/components/ui/alert';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { AdminSection, BanReasonForm, emptyText, SearchForm } from './AdminParts';
import { formatDate } from './adminLabels';

interface Props {
  onSessionExpired: () => void;
}

/**
 * The Quick checks tab: the newest Quick check sets with every question and its answer, searchable
 * by title, like the Flashcards tab. Rewrite deletes a bad set (and everyone's answers to it) so the
 * AI writes a new one in the background. Questions came from the LLM and titles from wikis and
 * papers: plain JSX text only.
 */
export default function QuickChecksTab({ onSessionExpired }: Props) {
  const [sets, setSets] = useState<AdminQuickCheckSet[]>([]);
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
    fetchAdminQuickCheckSets(query)
      .then((found) => {
        if (!cancelled) setSets(found);
      })
      .catch((failure: unknown) => {
        if (cancelled) return;
        if (isSessionExpired(failure)) onSessionExpired();
        else setError(failure instanceof Error ? failure.message : 'Could not load the Quick check sets.');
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
  async function rewrite(set: AdminQuickCheckSet, reason: string) {
    setError(null);
    setMessage(null);
    try {
      await rewriteQuickCheckSet(set.id, reason);
      setSets((current) => current.filter((item) => item.id !== set.id));
      setPending(null);
      setMessage(`The Quick check questions for "${set.title}" will be written again by the background writer, usually within the hour.`);
    } catch (failure) {
      if (isSessionExpired(failure)) onSessionExpired();
      else setError(failure instanceof Error ? failure.message : "Couldn't rewrite the questions. Try again.");
    }
  }

  return (
    <AdminSection
      id="admin-quick-checks"
      title="Quick checks"
      icon={<CircleHelp />}
      description="The newest Quick check questions the AI wrote from Quick reads, with their answers. Rewrite deletes a bad set, and everyone's answers to it, so the AI writes a new one in the background."
    >
      <SearchForm label="Search Quick check sets by title" placeholder="Search by title" value={search} onChange={setSearch} onSubmit={submit} />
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
      <div className="admin-quick-check-list flex max-h-[40rem] flex-col gap-3 overflow-y-auto pr-1">
        {sets.length === 0 && (
          <p className="py-4 text-center text-sm text-muted-foreground">{emptyText(loaded, 'No Quick check sets.')}</p>
        )}
        {sets.map((set) => (
          <article key={set.id} aria-label={set.title} className="admin-quick-check-set flex flex-col gap-3 rounded-lg border p-4">
            <div className="flex flex-wrap items-start justify-between gap-2">
              <div className="flex flex-col gap-1">
                <p className="font-medium">{set.title}</p>
                <p className="text-xs text-muted-foreground">
                  {`Written ${formatDate(set.createdAt)} from ${set.sourceName} (${set.topic}) by ${set.model}`}
                </p>
                <div className="flex flex-wrap gap-1">
                  <Badge variant="outline">{`${set.questions.length} questions`}</Badge>
                  <Badge variant="outline">{`Answered by ${set.answeredBy}`}</Badge>
                </div>
              </div>
              {pending === set.id ? (
                <BanReasonForm verb="rewriteQuickChecks" label={set.title} onCancel={() => setPending(null)} onConfirm={(reason) => rewrite(set, reason)} />
              ) : (
                <Button size="sm" variant="destructive-outline" aria-label={`Rewrite the Quick check questions for ${set.title}`} onClick={() => setPending(set.id)}>
                  Rewrite
                </Button>
              )}
            </div>
            <ol className="flex list-decimal flex-col gap-2 pl-5 text-sm">
              {set.questions.map((question) => (
                <li key={question.id} className="break-words">
                  <p className="font-medium">{question.question}</p>
                  <ul className="text-muted-foreground">
                    {question.options.map((option, index) => (
                      <li key={index} className={index === question.answerIndex ? 'font-medium text-success' : undefined}>
                        {index === question.answerIndex ? `${option} (answer)` : option}
                      </li>
                    ))}
                  </ul>
                  <p className="text-xs text-muted-foreground">{question.explanation}</p>
                </li>
              ))}
            </ol>
          </article>
        ))}
      </div>
    </AdminSection>
  );
}
