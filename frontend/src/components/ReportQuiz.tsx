import { useState, type FormEvent } from 'react';
import { Flag, Loader2 } from 'lucide-react';
import { ApiError } from '../api/client';
import { MAX_REPORT_DETAILS, reportQuiz, type ReportReason } from '../api/quizReports';

const REASONS: { id: ReportReason; label: string }[] = [
  { id: 'wrong_answer', label: 'An answer is wrong' },
  { id: 'confusing', label: 'A question is confusing' },
  { id: 'not_about_video', label: "It's not about this video" },
  { id: 'other', label: 'Something else' },
];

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

  async function submit(event: FormEvent) {
    event.preventDefault();
    if (reason === null || state.kind === 'sending') return;
    setState({ kind: 'sending' });
    try {
      const { updated } = await reportQuiz(youtubeId, reason, details);
      setState({ kind: 'sent', updated });
    } catch (err) {
      if (err instanceof ApiError && err.status === 401) {
        setState({ kind: 'guest' });
        return;
      }
      // Backend messages (like the rate limit) are written for users; anything else gets ours.
      const message = err instanceof ApiError && err.status !== 0 ? err.message : "Couldn't send your report. Try again.";
      setState({ kind: 'open', error: message });
    }
  }

  if (state.kind === 'closed') {
    return (
      <button
        type="button"
        className="report-quiz inline-flex cursor-pointer items-center gap-1 self-start rounded px-1 text-xs text-muted-foreground transition-colors duration-150 hover:text-foreground"
        onClick={() => setState({ kind: 'open' })}
      >
        <Flag aria-hidden="true" className="size-3" />
        Report
      </button>
    );
  }

  if (state.kind === 'sent' || state.kind === 'guest') {
    return (
      <p className="report-quiz-status text-xs text-muted-foreground" role="status">
        {state.kind === 'guest'
          ? 'Log in to report a problem.'
          : state.updated
            ? 'Thanks. Your report was updated.'
            : 'Thanks for the report. An admin will take a look.'}
      </p>
    );
  }

  return (
    <form className="report-quiz-form flex flex-col gap-2 rounded-lg border bg-card p-3 text-xs" onSubmit={submit} aria-labelledby={`${prefix}-title`}>
      <p id={`${prefix}-title`} className="font-medium">What&apos;s wrong with this summary or quiz?</p>
      <div role="radiogroup" aria-labelledby={`${prefix}-title`} className="grid gap-1 sm:grid-cols-2">
        {REASONS.map((r) => (
          <label key={r.id} className="flex cursor-pointer items-center gap-2">
            <input
              type="radio"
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
          className="h-8 rounded-md border bg-background px-2 text-xs"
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
          className="inline-flex cursor-pointer items-center gap-1.5 rounded-md border bg-background px-3 py-1.5 font-medium transition-colors duration-150 hover:bg-accent disabled:cursor-default disabled:opacity-60"
          disabled={reason === null || state.kind === 'sending'}
        >
          {state.kind === 'sending' && <Loader2 aria-hidden="true" className="size-3.5 animate-spin" />}
          Send report
        </button>
        <button
          type="button"
          className="cursor-pointer rounded-md px-2 py-1.5 text-muted-foreground transition-colors duration-150 hover:bg-accent"
          onClick={() => setState({ kind: 'closed' })}
        >
          Cancel
        </button>
      </div>
    </form>
  );
}
