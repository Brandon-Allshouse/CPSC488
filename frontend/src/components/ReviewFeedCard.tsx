import { memo, useRef, useState } from 'react';
import { CheckCircle2, Loader2, Play, RotateCcw, XCircle } from 'lucide-react';
import { ApiError, HttpStatus, isSessionExpired, messageFromServer } from '../api/client';
import type { SavedVideo } from '../api/feed';
import { retryMissedQuestion, type DueQuestion, type RetryResult } from '../api/missedQuestions';
import { Badge } from '@/components/ui/badge';
import { comesBack, reviewKey } from '@/lib/reviewCards';
import { cn } from '@/lib/utils';
import { thumbnailUrl } from '@/lib/youtube';

interface Props {
  /** A missed question that's due (from /api/me/review/due). Never has the answer. */
  question: DueQuestion;
  /** Opens the video the question came from in the feed. */
  onOpenVideo: (video: SavedVideo) => void;
}

/** The card's element id. Video ids are letters, digits, - and _, so it's always a safe id. */
export function reviewCardId(question: DueQuestion) {
  return `review-${reviewKey(question).replace(':', '-')}`;
}

/**
 * A Review card in the feed: one quiz question the user got wrong, with the video it came from.
 * The answer is checked on the server by the same retry as Your videos → Review: right clears it,
 * wrong shows the answer and brings it back later (1, 3, then 7 days). Never changes points. As
 * tall as a video card, so scrolling and snapping work the same.
 */
function ReviewFeedCard({ question, onOpenVideo }: Props) {
  const [choice, setChoice] = useState<number | null>(null);
  const [result, setResult] = useState<RetryResult | null>(null);
  const [sending, setSending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const pending = useRef(false);
  const id = reviewCardId(question);

  // One answer per card. The ref catches a second click before the buttons re-render disabled.
  async function answer(picked: number) {
    if (pending.current || result) return;
    pending.current = true;
    setSending(true);
    setChoice(picked);
    setError(null);
    try {
      setResult(await retryMissedQuestion(question.youtubeId, question.questionIndex, picked));
    } catch (err) {
      setChoice(null);
      if (isSessionExpired(err)) {
        setError('Your session ended. Log in again to review.');
      } else if (err instanceof ApiError && err.status === HttpStatus.NotFound) {
        setError('This question is already cleared, or its quiz changed. Scroll on.');
      } else {
        setError(messageFromServer(err) ?? "Couldn't check your answer. Try again.");
      }
    } finally {
      pending.current = false;
      setSending(false);
    }
  }

  const back = result && !result.cleared ? comesBack(result.dueAt) : null;

  return (
    <article id={id} aria-labelledby={`${id}-title`} className="video-card review-feed-card mx-auto flex h-full w-full max-w-3xl shrink-0 flex-col justify-center gap-4 px-4 py-4 sm:px-6">
      <section className="flex max-h-full flex-col gap-4 overflow-y-auto rounded-xl border bg-card p-6 shadow-2xl sm:p-8">
        <div className="flex flex-wrap items-center gap-2 text-sm text-muted-foreground">
          <span className="flex items-center gap-1.5 rounded-full bg-primary-soft px-2.5 py-0.5 font-medium text-primary">
            <RotateCcw aria-hidden="true" className="size-4" />
            <span id={`${id}-title`}>Review</span>
          </span>
          <span className="text-xs">You missed this one. Get it right to clear it. Points don't change.</span>
        </div>

        {/* Titles come from YouTube and questions from the LLM: plain JSX text only. */}
        <button
          type="button"
          className="flex cursor-pointer items-center gap-3 rounded-md text-left text-sm text-muted-foreground hover:text-primary"
          title="Watch in your feed"
          onClick={() => onOpenVideo({ youtubeId: question.youtubeId, title: question.videoTitle, creator: question.creator })}
        >
          <img src={thumbnailUrl(question.youtubeId, 'mq')} alt="" loading="lazy" className="aspect-video w-24 shrink-0 rounded-md border object-cover" />
          <span className="min-w-0">
            <span className="flex items-center gap-1 text-xs"><Play aria-hidden="true" className="size-3" />From the video</span>
            <span className="block font-medium break-words">{question.videoTitle}</span>
          </span>
        </button>

        <p className="text-lg font-semibold break-words">{question.question}</p>

        <div className="grid gap-2 sm:grid-cols-2" role="group" aria-label="Options">
          {question.options.map((option, index) => {
            const isAnswer = result !== null && index === result.answerIndex;
            const isChoice = choice === index;
            return (
              <button
                key={index}
                type="button"
                className={cn(
                  'review-option flex flex-wrap cursor-pointer items-start gap-2 rounded-md border px-3 py-2 text-left text-sm transition-colors duration-150 hover:bg-accent disabled:cursor-default',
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
                {index === question.yourChoice && <Badge variant="outline" className="shrink-0">Your first answer</Badge>}
              </button>
            );
          })}
        </div>

        {error && <p role="alert" className="text-sm text-destructive">{error}</p>}
        <div role="status" className="text-sm text-muted-foreground">
          {result && (
            <p>
              <strong className={result.correct ? 'text-success' : 'text-destructive'}>
                {result.cleared ? 'Cleared. ' : 'Not quite. '}
              </strong>
              {result.explanation}
              {!result.correct && (back ? ` It comes back in your feed ${back}.` : ' It comes back in your feed later.')}
            </p>
          )}
        </div>
      </section>
    </article>
  );
}

export default memo(ReviewFeedCard);
