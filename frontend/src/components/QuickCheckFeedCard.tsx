import { memo, useRef, useState } from 'react';
import { CheckCircle2, CircleHelp, ExternalLink, Loader2, XCircle } from 'lucide-react';
import { ApiError, HttpStatus, messageFromServer } from '../api/client';
import { answerQuickCheck, type QuickCheck, type QuickCheckResult } from '../api/quickChecks';
import { quickCheckCardId } from '@/lib/quickCheckCards';
import { cn } from '@/lib/utils';

interface Props {
  /** One question from /api/quick-checks. Never has the answer. */
  check: QuickCheck;
}

/**
 * Where the question came from, with the credit each source's license asks for (like the
 * Flashcards card), and that the AI wrote it and can get it wrong.
 */
function Credit({ check }: { check: QuickCheck }) {
  return (
    <p>
      AI-written from{' '}
      <a href={check.url} target="_blank" rel="noopener noreferrer" className="underline underline-offset-2 hover:text-foreground">
        {check.title}
        <ExternalLink aria-hidden="true" className="ml-0.5 inline size-3" />
        <span className="sr-only"> (opens in a new tab)</span>
      </a>{' '}
      on {check.sourceName}, which is shared under{' '}
      <a href={check.licenseUrl} target="_blank" rel="noopener noreferrer license" className="underline underline-offset-2 hover:text-foreground">
        {check.license}
      </a>
      . It can be wrong.
    </p>
  );
}

/**
 * A Quick check card in the feed: one multiple-choice question about a picked topic, written by
 * AI from a Quick read. The answer is checked on the server, which only then says which option was
 * right and why. Practice only: no points. Options are buttons, so Tab and Enter or Space work. As
 * tall as a video card, so scrolling and snapping work the same.
 */
function QuickCheckFeedCard({ check }: Props) {
  const [choice, setChoice] = useState<number | null>(null);
  const [result, setResult] = useState<QuickCheckResult | null>(null);
  const [sending, setSending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const pending = useRef(false);
  const id = quickCheckCardId(check);

  // One answer per card. The ref catches a second click before the buttons re-render disabled.
  async function answer(picked: number) {
    if (pending.current || result) return;
    pending.current = true;
    setSending(true);
    setChoice(picked);
    setError(null);
    try {
      setResult(await answerQuickCheck(check.id, picked));
    } catch (err) {
      setChoice(null);
      if (err instanceof ApiError && err.status === HttpStatus.NotFound) {
        setError("This question isn't available any more. Scroll on for more.");
      } else {
        setError(messageFromServer(err) ?? "Couldn't check your answer. Try again.");
      }
    } finally {
      pending.current = false;
      setSending(false);
    }
  }

  return (
    <article id={id} aria-labelledby={`${id}-title`} className="video-card quick-check-feed-card mx-auto flex h-full w-full max-w-3xl shrink-0 flex-col justify-center gap-4 px-4 py-4 sm:px-6">
      <section className="flex max-h-full flex-col gap-4 overflow-y-auto rounded-xl border bg-card p-6 shadow-2xl sm:p-8">
        <div className="flex flex-wrap items-center gap-2 text-sm text-muted-foreground">
          <span className="flex items-center gap-1.5 rounded-full bg-primary-soft px-2.5 py-0.5 font-medium text-primary">
            <CircleHelp aria-hidden="true" className="size-4" />
            <span id={`${id}-title`}>Quick check</span>
          </span>
          {/* Topic names come from our catalog or users, titles from wikis and papers: plain JSX text only. */}
          <span className="rounded-full border bg-secondary px-2.5 py-0.5 text-xs font-medium text-secondary-foreground">{check.topicName}</span>
          <span className="text-xs">From {check.sourceName}: {check.title}. Practice only, no points.</span>
        </div>

        {/* Questions and options come from the LLM: plain JSX text only. */}
        <p className="text-lg font-semibold break-words">{check.question}</p>

        <div className="grid gap-2 sm:grid-cols-2" role="group" aria-label="Options">
          {check.options.map((option, index) => {
            const isAnswer = result !== null && index === result.answerIndex;
            const isChoice = choice === index;
            return (
              <button
                key={index}
                type="button"
                className={cn(
                  'quick-check-option flex flex-wrap cursor-pointer items-start gap-2 rounded-md border px-3 py-2 text-left text-sm transition-colors duration-150 hover:bg-accent disabled:cursor-default',
                  isAnswer && 'border-success bg-success-soft hover:bg-success-soft',
                  result && isChoice && !isAnswer && 'border-destructive bg-destructive-soft hover:bg-destructive-soft',
                  result && !isAnswer && !isChoice && 'text-muted-foreground hover:bg-transparent',
                )}
                aria-pressed={isChoice}
                disabled={sending || result !== null}
                onClick={() => void answer(index)}
              >
                {sending && isChoice && <Loader2 aria-label="Checking" className="mt-0.5 size-4 shrink-0 animate-spin" />}
                {isAnswer && <CheckCircle2 aria-label="Correct answer" className="mt-0.5 size-4 shrink-0 text-success" />}
                {result && isChoice && !isAnswer && <XCircle aria-label="Your answer" className="mt-0.5 size-4 shrink-0 text-destructive" />}
                <span className="min-w-[7rem] flex-1 break-words">{option}</span>
              </button>
            );
          })}
        </div>

        {error && <p role="alert" className="text-sm text-destructive">{error}</p>}
        <div role="status" className="text-sm text-muted-foreground">
          {result && (
            <p>
              <strong className={result.correct ? 'text-success' : 'text-destructive'}>
                {result.correct ? 'Right. ' : 'Not quite. '}
              </strong>
              {result.explanation}
              {result.countsTowardGoal && ' Counted toward your daily goal.'}
            </p>
          )}
        </div>

        <footer className="border-t pt-4 text-xs text-muted-foreground">
          <Credit check={check} />
        </footer>
      </section>
    </article>
  );
}

export default memo(QuickCheckFeedCard);
