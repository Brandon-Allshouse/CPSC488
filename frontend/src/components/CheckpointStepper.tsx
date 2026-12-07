import { useEffect, useRef, useState } from 'react';
import { ArrowLeft, ArrowRight, Award, CheckCircle2, Loader2, XCircle } from 'lucide-react';
import { ApiError, HttpStatus, isSessionExpired, messageFromServer } from '../api/client';
import { answerCheckpoint, type Checkpoint, type CheckpointAnswer, type CheckpointAnswerResult } from '../api/mastery';
import { cn } from '@/lib/utils';

// Where each question is at. The right answer only arrives from the backend after answering.
type QuestionState =
  | { kind: 'open'; error?: string }
  | { kind: 'checking'; choice: number }
  | { kind: 'done'; answer: CheckpointAnswer }
  // Its quiz was replaced while the checkpoint was open, so the backend took it out.
  | { kind: 'dropped' };

interface Props {
  checkpoint: Checkpoint;
  /** The checkpoint is over (passed, failed or void), with the last answer's numbers. */
  onFinished?: (result: CheckpointAnswerResult) => void;
  /** Leaves the checkpoint; it stays open on the server until it's finished or runs out of time. */
  onClose: () => void;
  closeLabel: string;
  onSessionExpired?: () => void;
}

// Shared look for the small text buttons, the same as the video quiz (StudyBox).
const STEP_BUTTON =
  'inline-flex cursor-pointer items-center gap-1.5 rounded-md border bg-card px-3 py-1.5 text-xs font-medium transition-colors duration-150 hover:bg-accent disabled:cursor-default disabled:opacity-50 disabled:hover:bg-card';

function initialState(checkpoint: Checkpoint): QuestionState[] {
  return checkpoint.questions.map((q) => (q.answer ? { kind: 'done', answer: q.answer } : { kind: 'open' }));
}

/**
 * A topic checkpoint, one question at a time like the quiz under a video: "Question 2 of 5", the
 * options, then the backend's verdict and explanation and Next. Back shows earlier questions with
 * their results. The backend grades it once every question is answered and says whether it passed;
 * the last screen shows that. Answers here never change points.
 */
export default function CheckpointStepper({ checkpoint, onFinished, onClose, closeLabel, onSessionExpired }: Props) {
  const questions = checkpoint.questions;
  const [states, setStates] = useState<QuestionState[]>(() => initialState(checkpoint));
  // Starts on the first question not answered yet, so a resumed checkpoint carries on.
  const [step, setStep] = useState<number | 'result'>(() => {
    const first = checkpoint.questions.findIndex((q) => !q.answer);
    return first < 0 ? 0 : first;
  });
  const [finished, setFinished] = useState<CheckpointAnswerResult | null>(null);
  // Set when the backend says the checkpoint is over for another reason (its time ran out).
  const [closed, setClosed] = useState<string | null>(null);
  const pending = useRef(false);
  const mounted = useRef(true);
  const headingRef = useRef<HTMLElement | null>(null);
  const nextRef = useRef<HTMLButtonElement>(null);
  const moved = useRef(false);
  const prefix = `checkpoint-${checkpoint.id}`;

  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; };
  }, []);

  // Focus follows Back/Next to the new question (or the result), never on first render.
  useEffect(() => {
    if (moved.current) headingRef.current?.focus();
  }, [step]);

  function go(next: number | 'result') {
    moved.current = true;
    setStep(next);
  }

  function update(index: number, next: QuestionState) {
    setStates((prev) => prev.map((s, i) => (i === index ? next : s)));
  }

  // Sends one answer. One at a time: the ref catches a double click before the buttons re-render.
  async function pick(index: number, choice: number) {
    if (pending.current) return;
    pending.current = true;
    update(index, { kind: 'checking', choice });
    try {
      const result = await answerCheckpoint(checkpoint.id, questions[index].position, choice);
      if (!mounted.current) return;
      if (result.dropped || result.correct === null || result.answerIndex === null) {
        update(index, { kind: 'dropped' });
      } else {
        update(index, {
          kind: 'done',
          answer: { choice, correct: result.correct, answerIndex: result.answerIndex, explanation: result.explanation ?? '' },
        });
      }
      if (result.finished) {
        setFinished(result);
        onFinished?.(result);
      }
      setTimeout(() => nextRef.current?.focus());
    } catch (err) {
      if (!mounted.current) return;
      if (isSessionExpired(err)) {
        onSessionExpired?.();
        return;
      }
      const message = messageFromServer(err) ?? "Couldn't check your answer. Try again.";
      // 404: the checkpoint is over (out of time); nothing more can be answered here.
      if (err instanceof ApiError && err.status === HttpStatus.NotFound) setClosed(message);
      update(index, { kind: 'open', error: message });
    } finally {
      pending.current = false;
    }
  }

  const done = states.filter((s) => s.kind === 'done');
  const right = done.filter((s) => s.answer.correct).length;
  const counted = states.filter((s) => s.kind !== 'dropped').length;

  const progress = (
    <div className="flex flex-col gap-1.5">
      <p className="checkpoint-progress text-xs text-muted-foreground" aria-live="polite">
        {`Answered ${done.length} of ${counted}`}
        {done.length > 0 && ` · ${right} right`}
        {` · ${checkpoint.passMark} right to pass`}
      </p>
      {/* One segment per question, like the video quiz. The text above says the same. */}
      <div className="flex gap-1" aria-hidden="true">
        {states.map((s, i) => (
          <span
            key={i}
            className={cn(
              'h-1.5 flex-1 rounded-full bg-muted transition-colors duration-300 motion-reduce:transition-none',
              s.kind === 'done' && (s.answer.correct ? 'bg-success' : 'bg-destructive'),
              s.kind === 'dropped' && 'bg-muted-foreground/30',
              i === step && 'ring-2 ring-primary/50',
            )}
          />
        ))}
      </div>
    </div>
  );

  if (step === 'result' && finished) {
    return (
      <section className="checkpoint flex flex-col gap-3" aria-label={`${checkpoint.topic} checkpoint`}>
        {progress}
        <div className="checkpoint-result flex animate-fade-in-up flex-col items-center gap-2 rounded-lg border bg-card p-4 text-center motion-reduce:animate-none">
          <p ref={(element) => { headingRef.current = element; }} tabIndex={-1} className="flex flex-col items-center gap-1 font-medium outline-none">
            {finished.result === 'passed' && <Award aria-hidden="true" className="size-8 text-primary" />}
            {finished.result !== 'void' && (
              <span className="text-3xl font-bold text-primary tabular-nums">{`${finished.right}/${finished.total}`}</span>
            )}
            <span>{resultText(finished, checkpoint)}</span>
          </p>
          <button type="button" className={STEP_BUTTON} onClick={onClose}>
            {closeLabel}
          </button>
        </div>
      </section>
    );
  }

  const index = step === 'result' ? 0 : step;
  const q = questions[index];
  const state = states[index];
  const answer = state.kind === 'done' ? state.answer : undefined;
  const choice = state.kind === 'checking' ? state.choice : answer?.choice;
  const settled = state.kind === 'done' || state.kind === 'dropped';
  const last = index === questions.length - 1;

  return (
    <section className="checkpoint flex flex-col gap-3" aria-label={`${checkpoint.topic} checkpoint`}>
      {progress}
      <fieldset key={index} className="checkpoint-question flex animate-fade-in-up flex-col gap-2 rounded-lg border bg-card p-3 motion-reduce:animate-none">
        <legend
          id={`${prefix}-q${index}`}
          ref={(element) => { headingRef.current = element; }}
          tabIndex={-1}
          className="float-left mb-1 flex w-full flex-col gap-0.5 outline-none"
        >
          <span className="text-xs font-normal text-muted-foreground">{`Question ${index + 1} of ${questions.length}`}</span>{' '}
          {/* Written by an LLM, title from YouTube: plain JSX text only. */}
          <span className="font-medium break-words">{q.question}</span>
          <span className="text-xs font-normal break-words text-muted-foreground">{`From: ${q.videoTitle}`}</span>
        </legend>
        <div className="grid gap-2 sm:grid-cols-2">
          {q.options.map((option, oi) => {
            const isAnswer = answer !== undefined && oi === answer.answerIndex;
            const isChoice = oi === choice;
            return (
              <button
                key={oi}
                type="button"
                className={cn(
                  'checkpoint-option flex cursor-pointer items-start gap-2 rounded-md border px-3 py-2 text-left text-sm transition-colors duration-150 hover:bg-accent disabled:cursor-default',
                  isAnswer && 'border-success bg-success-soft hover:bg-success-soft',
                  answer && isChoice && !isAnswer && 'border-destructive bg-destructive-soft hover:bg-destructive-soft',
                  answer && !isAnswer && !isChoice && 'text-muted-foreground hover:bg-transparent',
                )}
                aria-pressed={isChoice}
                disabled={state.kind !== 'open' || closed !== null}
                onClick={() => void pick(index, oi)}
              >
                {state.kind === 'checking' && isChoice && <Loader2 aria-label="Checking" className="mt-0.5 size-4 shrink-0 animate-spin" />}
                {isAnswer && <CheckCircle2 aria-label="Correct answer" className="mt-0.5 size-4 shrink-0 text-success" />}
                {answer && isChoice && !isAnswer && <XCircle aria-label="Your answer" className="mt-0.5 size-4 shrink-0 text-destructive" />}
                <span className="min-w-0 flex-1 break-words">{option}</span>
              </button>
            );
          })}
        </div>
        {state.kind === 'open' && state.error && (
          <p className="text-sm text-destructive" role="alert">{state.error}</p>
        )}
        <div role="status" className="text-sm text-muted-foreground">
          {answer && (
            <p>
              <strong className={answer.correct ? 'text-success' : 'text-destructive'}>
                {answer.correct ? 'Correct. ' : 'Not quite. '}
              </strong>
              {answer.explanation}
            </p>
          )}
          {state.kind === 'dropped' && (
            <p>This question's quiz was replaced, so it was taken out. It doesn't count either way.</p>
          )}
        </div>
      </fieldset>
      <div className="flex items-center justify-between gap-2">
        <button type="button" className={STEP_BUTTON} disabled={index === 0} onClick={() => go(index - 1)}>
          <ArrowLeft aria-hidden="true" className="size-3.5" />
          Back
        </button>
        {closed !== null ? (
          <button type="button" className={STEP_BUTTON} onClick={onClose}>{closeLabel}</button>
        ) : finished ? (
          <button ref={nextRef} type="button" className={STEP_BUTTON} disabled={!settled} onClick={() => go('result')}>
            See your result
            <ArrowRight aria-hidden="true" className="size-3.5" />
          </button>
        ) : (
          <button ref={nextRef} type="button" className={STEP_BUTTON} disabled={!settled || last} onClick={() => go(index + 1)}>
            Next question
            <ArrowRight aria-hidden="true" className="size-3.5" />
          </button>
        )}
      </div>
      <p className="text-xs text-muted-foreground">
        {`Open until ${new Date(checkpoint.expiresAt).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' })}. Checkpoints don't change your points.`}
      </p>
    </section>
  );
}

/** The line on the result screen. */
export function resultText(result: CheckpointAnswerResult, checkpoint: Checkpoint): string {
  if (checkpoint.kind === 'placement') {
    if (result.result === 'passed') {
      return `You passed the placement. ${checkpoint.topic} is now level ${result.level}.`;
    }
    if (result.result === 'failed') {
      return `You got ${result.right} of ${result.total} right and needed ${Math.max(0, result.total - 1)}. You can take another ${checkpoint.topic} placement tomorrow, or keep answering quiz questions to level up there.`;
    }
  }
  if (result.result === 'passed') {
    return `You passed. ${checkpoint.topic} is now level ${result.level}.`;
  }
  if (result.result === 'failed') {
    return `You got ${result.right} of ${result.total} right and needed ${Math.max(0, result.total - 1)}. You can try again in an hour.`;
  }
  return "Every question in this checkpoint was taken out because its quiz was replaced, so it doesn't count either way. Start a new one when you're ready.";
}
