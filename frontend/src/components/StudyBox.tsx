import { useEffect, useRef, useState } from 'react';
import { ArrowLeft, ArrowRight, CheckCircle2, Flame, ListChecks, Loader2, RotateCcw, Sparkles, Trophy, XCircle } from 'lucide-react';
import { messageFromServer } from '../api/client';
import { answerVideoQuestion, fetchVideoStudy, type AnswerResult, type StudyQuestion, type VideoStudy } from '../api/study';
import { cn } from '@/lib/utils';
import ReportQuiz from './ReportQuiz';

// How often to ask whether the summary is done, and when to stop asking. One usually takes about
// 10 seconds now (often 0, thanks to feed prefetch), so 2 s polls add ~1 s of wait on average.
// A poll for a finished video is one indexed lookup, so this is cheap.
export const STUDY_POLL_MS = 2000;
// One still pending after this long is a slow one (a long transcript or a queue), so ask less
// often: about 45 checks instead of 90 before giving up.
export const STUDY_SLOW_AFTER_MS = 30 * 1000;
// How often to ask once a video counts as slow.
export const STUDY_SLOW_POLL_MS = 5000;
// Stop asking after this long and offer "Try again" instead of spinning forever.
export const STUDY_GIVE_UP_MS = 3 * 60 * 1000;

// One state per thing the box can show, so it can never show a summary and an error at once.
type State =
  | { kind: 'idle' }
  | { kind: 'working' }
  | { kind: 'ready'; summary: string; questions: StudyQuestion[]; fromTranscript: boolean }
  | { kind: 'busy' | 'unavailable' | 'slow' }
  // message: the backend's own words (like its rate limit), else ours
  | { kind: 'error'; message?: string };

const MESSAGES: Record<'busy' | 'unavailable' | 'slow' | 'error', string> = {
  busy: 'Lots of videos are waiting for a summary right now. Try again in a minute.',
  unavailable: "The summary writer isn't running right now. Try again later.",
  slow: 'This one is taking longer than usual. Try again in a minute.',
  error: "Couldn't load the summary. Check your connection and try again.",
};

interface Props {
  youtubeId: string;
  /** Starts loading without a click, e.g. once the video is playing. */
  autoStart?: boolean;
  /** Shows a "See the leaderboard" button once the quiz is done. */
  onShowLeaderboard?: () => void;
}

/**
 * The "Video Summary" box under a video: a short summary and a quick quiz, both written by the
 * backend's LLM from the video's captions when it can get them, else its title and description.
 * Loaded only when asked for (or when the video plays), so scrolling past videos doesn't queue
 * work for every one of them. Answers are checked by the backend, which also keeps score for
 * signed-in users (first answer only).
 */
export default function StudyBox({ youtubeId, autoStart = false, onShowLeaderboard }: Props) {
  const [state, setState] = useState<State>({ kind: 'idle' });
  const run = useRef(0);
  const pollTimer = useRef<ReturnType<typeof setTimeout>>(undefined);

  // Stop checking when the card goes away, including a wait that's already counting down, so a
  // long feed doesn't keep a timer alive for every card scrolled past.
  useEffect(() => () => {
    run.current += 1;
    clearTimeout(pollTimer.current);
  }, []);

  // Asks for the summary and keeps asking while it's still being written: every 2 s, then every 5 s
  // once it's slow, until it's ready, fails or STUDY_GIVE_UP_MS passes. Each call gets a run id;
  // a newer call or the card going away changes run.current, which ends the old loop.
  async function load() {
    const id = ++run.current;
    const started = Date.now();
    setState({ kind: 'working' });
    while (id === run.current) {
      let study: VideoStudy;
      try {
        study = await fetchVideoStudy(youtubeId);
      } catch (err) {
        // A 429 is a "wait a minute", not a connection problem, so show what the backend said.
        if (id === run.current) setState({ kind: 'error', message: messageFromServer(err) });
        return;
      }
      if (id !== run.current) return;
      if (study.status === 'ready') {
        setState({ kind: 'ready', summary: study.summary, questions: study.questions, fromTranscript: study.source === 'transcript' });
        return;
      }
      if (study.status !== 'pending') {
        setState({ kind: study.status });
        return;
      }
      if (Date.now() - started >= STUDY_GIVE_UP_MS) {
        setState({ kind: 'slow' });
        return;
      }
      const wait = Date.now() - started < STUDY_SLOW_AFTER_MS ? STUDY_POLL_MS : STUDY_SLOW_POLL_MS;
      await new Promise((resolve) => {
        pollTimer.current = setTimeout(resolve, wait);
      });
    }
  }

  useEffect(() => {
    if (autoStart && state.kind === 'idle') void load();
    // Only autoStart matters here: load() reads youtubeId, which never changes for a card.
  }, [autoStart]);

  return (
    <div className="video-summary-label study-box mt-1 flex flex-col gap-3 rounded-lg border border-primary/30 bg-primary-soft p-3 text-sm">
      <p className="flex items-center gap-2">
        <Sparkles aria-hidden="true" className="size-4 text-primary" />
        <strong>Video Summary</strong>
      </p>

      {state.kind === 'idle' && (
        <div className="flex flex-wrap items-center justify-between gap-2">
          <p className="text-muted-foreground">A short summary and a quiz of up to 5 questions on this video.</p>
          <button
            type="button"
            className="study-start inline-flex cursor-pointer items-center gap-1.5 rounded-md border bg-card px-3 py-1.5 text-xs font-medium transition-colors duration-150 hover:bg-accent"
            onClick={() => void load()}
          >
            Summarize and quiz me
          </button>
        </div>
      )}

      {state.kind === 'working' && (
        <p className="flex items-center gap-2 text-muted-foreground" role="status">
          <Loader2 aria-hidden="true" className="size-4 animate-spin" />
          Writing a summary and quiz. This usually takes under a minute.
        </p>
      )}

      {(state.kind === 'busy' || state.kind === 'unavailable' || state.kind === 'slow' || state.kind === 'error') && (
        <div className="flex flex-wrap items-center justify-between gap-2">
          <p className="text-muted-foreground" role="status">{state.kind === 'error' ? (state.message ?? MESSAGES.error) : MESSAGES[state.kind]}</p>
          <button
            type="button"
            className="inline-flex cursor-pointer items-center gap-1.5 rounded-md border bg-card px-3 py-1.5 text-xs font-medium transition-colors duration-150 hover:bg-accent"
            onClick={() => void load()}
          >
            <RotateCcw aria-hidden="true" className="size-3.5" />
            Try again
          </button>
        </div>
      )}

      {state.kind === 'ready' && (
        <>
          {/* Written by an LLM. Plain JSX text only; never dangerouslySetInnerHTML. */}
          <p className="study-summary leading-relaxed">{state.summary}</p>
          <Quiz youtubeId={youtubeId} questions={state.questions} onShowLeaderboard={onShowLeaderboard} />
          <p className="text-xs text-muted-foreground">
            {state.fromTranscript
              ? 'Written by AI from what the video says (its captions), so it can get things wrong.'
              : "Written by AI from the video's title and description, so it can get things wrong."}
          </p>
          <ReportQuiz youtubeId={youtubeId} />
        </>
      )}
    </div>
  );
}

// Where each question is at. The right answer only arrives from the backend after answering.
type QuestionState =
  | { kind: 'open'; error?: string }
  | { kind: 'checking'; choice: number }
  | { kind: 'done'; choice: number; result: AnswerResult };

// Shared look for the quiz's small text buttons (Back, Next, Retake...).
const QUIZ_BUTTON =
  'inline-flex cursor-pointer items-center gap-1.5 rounded-md border bg-card px-3 py-1.5 text-xs font-medium transition-colors duration-150 hover:bg-accent disabled:cursor-default disabled:opacity-50 disabled:hover:bg-card';

/**
 * The quiz under a summary, one question at a time so 5 questions fit in a feed card: "Question 2
 * of 5", the options, and once answered the backend's verdict and a Next button. Back goes to
 * earlier questions (answered ones show their result). After the last one comes a score screen,
 * with "Review answers" to step through them again. Each answer is sent to the backend, which says
 * whether it was right and scores it; "Retake" only resets this screen, since the backend scores
 * first answers only.
 */
function Quiz({
  youtubeId,
  questions,
  onShowLeaderboard,
}: {
  youtubeId: string;
  questions: StudyQuestion[];
  onShowLeaderboard?: () => void;
}) {
  const [states, setStates] = useState<QuestionState[]>(() => questions.map(() => ({ kind: 'open' })));
  // Which question is showing, or 'score' for the score screen.
  const [step, setStep] = useState<number | 'score'>(0);
  const done = states.filter((s) => s.kind === 'done');
  const correct = done.filter((s) => s.result.correct).length;
  const points = done.reduce((sum, s) => sum + s.result.pointsEarned, 0);
  const signedIn = done.some((s) => s.result.signedIn);
  const allDone = done.length === questions.length;
  const prefix = `quiz-${encodeURIComponent(youtubeId)}`;
  // Focus follows Back/Next/Review to the new question (or score), so keyboard and screen reader
  // users land on it. Not on first render: loading a quiz shouldn't pull focus off the video.
  const headingRef = useRef<HTMLElement | null>(null);
  const setHeading = (element: HTMLElement | null) => {
    headingRef.current = element;
  };
  const nextRef = useRef<HTMLButtonElement>(null);
  const moved = useRef(false);

  useEffect(() => {
    if (moved.current) headingRef.current?.focus();
  }, [step]);

  function go(next: number | 'score') {
    moved.current = true;
    setStep(next);
  }

  // Replaces one question's state, leaving the others as they are.
  function update(qi: number, next: QuestionState) {
    setStates((prev) => prev.map((s, i) => (i === qi ? next : s)));
  }

  // Sends one answer and shows the backend's verdict; on failure the question opens again. After
  // a verdict, focus goes to Next so the answer, explanation and Next are one Tab-free Enter away.
  async function pick(qi: number, choice: number) {
    update(qi, { kind: 'checking', choice });
    try {
      update(qi, { kind: 'done', choice, result: await answerVideoQuestion(youtubeId, qi, choice) });
      setTimeout(() => nextRef.current?.focus());
    } catch (err) {
      // Backend messages (like the rate limit) are written for users; anything else gets ours.
      const message = messageFromServer(err) ?? "Couldn't check your answer. Try again.";
      update(qi, { kind: 'open', error: message });
    }
  }

  function retake() {
    setStates(questions.map(() => ({ kind: 'open' })));
    go(0);
  }

  const progress = (
    <div className="flex flex-col gap-1.5">
      {/* polite, so screen readers hear the count after each answer without being interrupted */}
      <p className="study-progress text-xs text-muted-foreground" aria-live="polite">
        {`Answered ${done.length} of ${questions.length}`}
        {done.length > 0 && ` · ${correct} right`}
      </p>
      {/* One segment per question: green right, red wrong, grey not answered yet, and a ring on the
          one showing. Classes only, no inline styles, so it fits the strict style-src in
          vite.config.ts. The text above says the same, so it's hidden from screen readers. */}
      <div className="study-progress-bar flex gap-1" aria-hidden="true">
        {states.map((s, i) => (
          <span
            key={i}
            className={cn(
              'h-1.5 flex-1 rounded-full bg-muted transition-colors duration-300 motion-reduce:transition-none',
              s.kind === 'done' && (s.result.correct ? 'bg-success' : 'bg-destructive'),
              i === step && 'ring-2 ring-primary/50',
            )}
          />
        ))}
      </div>
    </div>
  );

  if (step === 'score') {
    return (
      <section className="study-quiz flex flex-col gap-3" aria-label="Quiz">
        {progress}
        <div className="study-score-screen flex animate-fade-in-up flex-col items-center gap-2 rounded-lg border bg-card p-4 text-center motion-reduce:animate-none">
          <p ref={setHeading} tabIndex={-1} className="study-score flex flex-col items-center gap-1 font-medium outline-none">
            <span className="text-3xl font-bold text-primary tabular-nums">{`${correct}/${questions.length}`}</span>
            <span>
              You got {correct} of {questions.length} right.
              {signedIn && points > 0 && ` +${points} points.`}
            </span>
          </p>
          <div className="flex flex-wrap justify-center gap-2">
            <button type="button" className={QUIZ_BUTTON} onClick={() => go(0)}>
              <ListChecks aria-hidden="true" className="size-3.5" />
              Review answers
            </button>
            <button type="button" className={QUIZ_BUTTON} onClick={retake}>
              <RotateCcw aria-hidden="true" className="size-3.5" />
              Retake
            </button>
            {onShowLeaderboard && (
              <button type="button" className={cn(QUIZ_BUTTON, 'study-leaderboard')} onClick={onShowLeaderboard}>
                <Trophy aria-hidden="true" className="size-3.5" />
                See the leaderboard
              </button>
            )}
          </div>
        </div>
      </section>
    );
  }

  const qi = step;
  const q = questions[qi];
  const state = states[qi];
  const result = state.kind === 'done' ? state.result : undefined;
  const choice = state.kind === 'open' ? undefined : state.choice;
  const last = qi === questions.length - 1;

  return (
    <section className="study-quiz flex flex-col gap-3" aria-label="Quiz">
      {progress}
      {/* key: a new fieldset per question, so the fade plays and no state leaks between them */}
      <fieldset key={qi} className="study-question flex animate-fade-in-up flex-col gap-2 rounded-lg border bg-card p-3 motion-reduce:animate-none">
        <legend
          id={`${prefix}-q${qi}`}
          ref={setHeading}
          tabIndex={-1}
          className="float-left mb-1 flex w-full flex-col gap-0.5 outline-none"
        >
          <span className="text-xs font-normal text-muted-foreground">{`Question ${qi + 1} of ${questions.length}`}</span>{' '}
          <span className="font-medium">{q.question}</span>
        </legend>
        <div className="grid gap-2 sm:grid-cols-2 xl:grid-cols-1">
          {q.options.map((option, oi) => {
            const isAnswer = result !== undefined && oi === result.answerIndex;
            const isChoice = oi === choice;
            return (
              <button
                key={oi}
                type="button"
                className={cn(
                  'study-option flex cursor-pointer items-start gap-2 rounded-md border px-3 py-2 text-left transition-colors duration-150 hover:bg-accent disabled:cursor-default',
                  isAnswer && 'border-success bg-success-soft hover:bg-success-soft',
                  result && isChoice && !isAnswer && 'border-destructive bg-destructive-soft hover:bg-destructive-soft',
                  result && !isAnswer && !isChoice && 'text-muted-foreground hover:bg-transparent',
                )}
                aria-pressed={isChoice}
                // also off while checking, so a double click can't send two answers
                disabled={state.kind !== 'open'}
                onClick={() => void pick(qi, oi)}
              >
                {state.kind === 'checking' && isChoice && (
                  <Loader2 aria-label="Checking" className="mt-0.5 size-4 shrink-0 animate-spin" />
                )}
                {isAnswer && <CheckCircle2 aria-label="Correct answer" className="mt-0.5 size-4 shrink-0 text-success" />}
                {result && isChoice && !isAnswer && (
                  <XCircle aria-label="Your answer" className="mt-0.5 size-4 shrink-0 text-destructive" />
                )}
                <span>{option}</span>
              </button>
            );
          })}
        </div>
        {state.kind === 'open' && state.error && (
          <p className="study-answer-error text-destructive" role="alert">
            {state.error}
          </p>
        )}
        {result && (
          <div className="study-explanation flex flex-col gap-1 text-muted-foreground" role="status">
            <p>
              <strong className={result.correct ? 'text-success' : 'text-destructive'}>
                {result.correct ? 'Correct. ' : 'Not quite. '}
              </strong>
              {result.explanation}
            </p>
            <PointsNote result={result} />
          </div>
        )}
      </fieldset>
      <div className="study-steps flex items-center justify-between gap-2">
        <button type="button" className={QUIZ_BUTTON} disabled={qi === 0} onClick={() => go(qi - 1)}>
          <ArrowLeft aria-hidden="true" className="size-3.5" />
          Back
        </button>
        {/* Next only once this one is answered, so nobody skips a question by accident; the last
            one leads to the score once every question is answered. */}
        {last ? (
          <button ref={nextRef} type="button" className={QUIZ_BUTTON} disabled={!allDone} onClick={() => go('score')}>
            See your score
            <ArrowRight aria-hidden="true" className="size-3.5" />
          </button>
        ) : (
          <button ref={nextRef} type="button" className={QUIZ_BUTTON} disabled={!result} onClick={() => go(qi + 1)}>
            Next question
            <ArrowRight aria-hidden="true" className="size-3.5" />
          </button>
        )}
      </div>
    </section>
  );
}

// What the answer did for your score. Only the first answer to each question counts.
function PointsNote({ result }: { result: AnswerResult }) {
  if (!result.signedIn) {
    return <p className="study-points text-xs">Log in to earn points.</p>;
  }
  if (!result.counted) {
    return <p className="study-points text-xs">You answered this one before, so it doesn&apos;t earn points again.</p>;
  }
  if (result.pointsEarned > 0) {
    return (
      <p className="study-points flex items-center gap-1 text-xs font-medium text-success">
        <Flame aria-hidden="true" className="size-3.5" />+{result.pointsEarned} points
        {result.streak !== null && result.streak > 0 && ` · ${result.streak}-day streak`}
      </p>
    );
  }
  return null;
}
