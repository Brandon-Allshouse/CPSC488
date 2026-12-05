import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Flag, Loader2 } from 'lucide-react';
import { isSessionExpired, messageFromServer } from '../api/client';
import { MAX_REPORT_DETAILS, reportQuiz, type ReportReason } from '../api/quizReports';

const REASONS: { id: ReportReason; label: string }[] = [
  { id: 'wrong_answer', label: 'An answer is wrong' },
  { id: 'confusing', label: 'A question is confusing' },
  { id: 'not_about_video', label: "It's not about this video" },
  { id: 'other', label: 'Something else' },
];

// The report form's steps. guest: a signed-out user tried, so the box says to sign in instead.
type State =
  | { kind: 'closed' }
  | { kind: 'open'; error?: string }
  | { kind: 'sending' }
  | { kind: 'sent'; updated: boolean }
  | { kind: 'guest' };

/**
 * The small "Report" link under a summary and quiz. Opens a short form (what's wrong, plus
 * optional words) and says what happened. Signed-in users only; the backend decides that, so a
 * guest who tries is asked to log in.
 */
export default function ReportQuiz({ youtubeId }: { youtubeId: string }) {
  const [state, setState] = useState<State>({ kind: 'closed' });
  const [reason, setReason] = useState<ReportReason | null>(null);
  const [details, setDetails] = useState('');
  const prefix = `report-${encodeURIComponent(youtubeId)}`;
  // Each step replaces the element that had focus, so keyboard users are put where they left off:
  // the first reason when the form opens, "Report" after Cancel, the thanks line after sending.
  const firstReason = useRef<HTMLInputElement>(null);
  const reportButton = useRef<HTMLButtonElement>(null);
  const statusLine = useRef<HTMLParagraphElement>(null);
  const moveFocus = useRef(false);
  useEffect(() => {
    if (!moveFocus.current) return;
    if (state.kind === 'closed') reportButton.current?.focus();
    else if (state.kind === 'open') firstReason.current?.focus();
    else if (state.kind === 'sent' || state.kind === 'guest') statusLine.current?.focus();
    else return;
    moveFocus.current = false;
  }, [state.kind]);

  // Changes step and asks the focus effect above to move focus to the new step.
  function go(next: State) {
    moveFocus.current = true;
    setState(next);
  }

  // Sends the report. A 401 means a guest (or an expired session), who is asked to log in instead.
  async function submit(event: FormEvent) {
    event.preventDefault();
    if (reason === null || state.kind === 'sending') return;
    setState({ kind: 'sending' });
    try {
      const { updated } = await reportQuiz(youtubeId, reason, details);
      go({ kind: 'sent', updated });
    } catch (err) {
      if (isSessionExpired(err)) {
        go({ kind: 'guest' });
        return;
      }
      // Backend messages (like the rate limit) are written for users; anything else gets ours.
      const message = messageFromServer(err) ?? "Couldn't send your report. Try again.";
      setState({ kind: 'open', error: message });
    }
  }

  if (state.kind === 'closed') {
    return (
      <button
        type="button"
        className="report-quiz inline-flex cursor-pointer items-center gap-1 self-start rounded px-1 text-xs text-muted-foreground transition-colors duration-150 hover:text-foreground"
        ref={reportButton}
        onClick={() => go({ kind: 'open' })}
      >
        <Flag aria-hidden="true" className="size-3" />
        Report
      </button>
    );
  }

  if (state.kind === 'sent' || state.kind === 'guest') {
    return (
      <p ref={statusLine} tabIndex={-1} className="report-quiz-status text-xs text-muted-foreground outline-none" role="status">
        {state.kind === 'guest'
          ? 'Log in to report a problem.'
          : state.updated
            ? 'Thanks. Your report was updated.'
            : 'Thanks for the report. An admin will take a look.'}
      </p>
    );
  }

  return (
    <form className="report-quiz-form flex flex-col gap-2 rounded-lg border bg-card p-3 text-xs" onSubmit={submit}
      onKeyDown={(e) => {
        if (e.key === 'Escape' && state.kind !== 'sending') go({ kind: 'closed' });
      }}
      aria-labelledby={`${prefix}-title`}
    >
      <p id={`${prefix}-title`} className="font-medium">What&apos;s wrong with this summary or quiz?</p>
      <div role="radiogroup" aria-labelledby={`${prefix}-title`} className="grid gap-1 sm:grid-cols-2">
        {REASONS.map((r, i) => (
          <label key={r.id} className="flex cursor-pointer items-center gap-2">
            <input
              type="radio"
              ref={i === 0 ? firstReason : undefined}
              name={`${prefix}-reason`}
              className="size-3.5 cursor-pointer accent-primary"
              checked={reason === r.id}
              onChange={() => setReason(r.id)}
            />
            {r.label}
          </label>
        ))}
      </div>
      <label className="flex flex-col gap-1">
        <span className="text-muted-foreground">More detail (optional)</span>
        <input
          className="h-8 rounded-md border border-input bg-card px-2 text-xs"
          value={details}
          maxLength={MAX_REPORT_DETAILS}
          onChange={(e) => setDetails(e.target.value)}
        />
      </label>
      {state.kind === 'open' && state.error && (
        <p className="text-destructive" role="alert">
          {state.error}
        </p>
      )}
      <div className="flex items-center gap-2">
        <button
          type="submit"
          className="inline-flex cursor-pointer items-center gap-1.5 rounded-md border bg-card px-3 py-1.5 font-medium transition-colors duration-150 hover:bg-accent disabled:cursor-default disabled:opacity-60"
          disabled={reason === null || state.kind === 'sending'}
        >
          {state.kind === 'sending' && <Loader2 aria-hidden="true" className="size-3.5 animate-spin" />}
          Send report
        </button>
        <button
          type="button"
          className="cursor-pointer rounded-md px-2 py-1.5 text-muted-foreground transition-colors duration-150 hover:bg-accent"
          onClick={() => go({ kind: 'closed' })}
        >
          Cancel
        </button>
      </div>
    </form>
  );
}
