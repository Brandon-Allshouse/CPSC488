import { useEffect, useRef, useState } from 'react';
import { CheckCircle2, CircleAlert, Clock, Layers, Loader2, RotateCcw, XCircle } from 'lucide-react';
import { ApiError, HttpStatus, isSessionExpired } from '../api/client';
import type { SavedVideo } from '../api/feed';
import { fetchMissedQuestions, retryMissedQuestion, type MissedQuestion, type MissedQuestions, type RetryResult } from '../api/missedQuestions';
import StatTile from './StatTile';
import { Alert } from '@/components/ui/alert';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { Card, CardContent, CardHeader } from '@/components/ui/card';
import { comesBack, comesBackLabel } from '@/lib/reviewCards';
import { cn } from '@/lib/utils';

interface Props {
  onOpenVideo: (video: SavedVideo) => void;
  onSessionExpired: () => void;
}

// A retry the user just made and what the backend said, so the result shows under the question.
type Attempt = { choice: number; result: RetryResult };

// Which questions the list shows: the ones due for review now (the same ones the feed's Review
// cards ask), or every one still on the list.
type Filter = 'due' | 'all';

// A question's key: its video plus its number in that video's quiz.
function keyOf(question: MissedQuestion) {
  return `${question.youtubeId}:${question.questionIndex}`;
}

/** The parent keys this component by account id; private data is discarded on account changes. */
export default function MissedQuestionsPanel({ onOpenVideo, onSessionExpired }: Props) {
  const [data, setData] = useState<MissedQuestions | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [retry, setRetry] = useState(0);
  const [attempts, setAttempts] = useState<Record<string, Attempt>>({});
  const [sending, setSending] = useState<{ key: string; choice: number } | null>(null);
  const [answerError, setAnswerError] = useState<{ key: string; message: string } | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  const [focusKey, setFocusKey] = useState<string | null>(null);
  // null until the first list arrives, which picks "Due now" if anything is due.
  const [filter, setFilter] = useState<Filter | null>(null);
  const pending = useRef(false);
  const mounted = useRef(false);
  const cards = useRef(new Map<string, HTMLElement>());
  const listTop = useRef<HTMLParagraphElement>(null);

  // Tracks whether the panel is still shown, so answers that arrive after it closes are dropped.
  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; };
  }, []);

  // Loads the list, and again each time Retry bumps `retry`. `cancelled` drops a replaced load.
  useEffect(() => {
    let cancelled = false;
    setLoading(true);
    setError(null);
    fetchMissedQuestions()
      .then((loaded) => {
        if (cancelled) return;
        setData(loaded);
        // A fresh list means wrong retries can be tried again.
        setAttempts({});
        setFilter((current) => current ?? (loaded.due > 0 ? 'due' : 'all'));
      })
      .catch((failure: unknown) => {
        if (cancelled) return;
        if (isSessionExpired(failure)) onSessionExpired();
        else setError(failure instanceof Error ? failure.message : 'Could not load your missed questions.');
      })
      .finally(() => { if (!cancelled) setLoading(false); });
    return () => { cancelled = true; };
  }, [retry]);

  // After "Next", keyboard and screen reader users land on the following question, not the page top.
  useEffect(() => {
    if (!focusKey) return;
    (cards.current.get(focusKey) ?? listTop.current)?.focus();
    setFocusKey(null);
  }, [focusKey, data]);

  // Takes one question off the screen and lowers the total, without asking the server again.
  function remove(key: string) {
    setData((current) => {
      if (!current) return current;
      const topics = current.topics
        .map((topic) => ({ ...topic, questions: topic.questions.filter((question) => keyOf(question) !== key) }))
        .filter((topic) => topic.questions.length > 0);
      const removed = current.topics.reduce((sum, topic) => sum + topic.questions.length, 0)
        - topics.reduce((sum, topic) => sum + topic.questions.length, 0);
      const due = topics.reduce((sum, topic) => sum + topic.questions.filter((question) => question.due).length, 0);
      return { total: Math.max(0, current.total - removed), due, topics };
    });
    setAttempts((current) => {
      const rest = { ...current };
      delete rest[key];
      return rest;
    });
  }

  // "Next" after a cleared question: removes it and moves focus to the question after it (or before
  // it, if it was the last) in the list as it's shown.
  function next(key: string) {
    const order = shownTopics.flatMap((topic) => topic.questions.map(keyOf));
    const at = order.indexOf(key);
    setFocusKey(order[at + 1] ?? order[at - 1] ?? 'top');
    remove(key);
  }

  // Reloads the list quietly (no loading spinner), e.g. after finding a question was already cleared.
  async function refresh() {
    try {
      const loaded = await fetchMissedQuestions();
      if (!mounted.current) return;
      setData(loaded);
      // Keep results only for questions still on the list, so the totals stay right.
      const keys = new Set(loaded.topics.flatMap((topic) => topic.questions.map(keyOf)));
      setAttempts((current) => Object.fromEntries(Object.entries(current).filter(([key]) => keys.has(key))));
    } catch (failure) {
      if (!mounted.current) return;
      if (isSessionExpired(failure)) onSessionExpired();
      else setError(failure instanceof Error ? failure.message : 'Could not load your missed questions.');
    }
  }

  // Sends one retry. One at a time: the ref catches a second click before the buttons re-render disabled.
  async function answer(question: MissedQuestion, choice: number) {
    if (pending.current) return;
    pending.current = true;
    const key = keyOf(question);
    setSending({ key, choice });
    setAnswerError(null);
    setMessage(null);
    try {
      const result = await retryMissedQuestion(question.youtubeId, question.questionIndex, choice);
      if (mounted.current) setAttempts((current) => ({ ...current, [key]: { choice, result } }));
    } catch (failure) {
      if (!mounted.current) return;
      if (isSessionExpired(failure)) onSessionExpired();
      else if (failure instanceof ApiError && failure.status === HttpStatus.NotFound) {
        // Usually cleared in another tab. Drop it now and reload so the rest of the list is current too.
        remove(key);
        setMessage('That question was already cleared. Your list is up to date.');
        await refresh();
      } else {
        setAnswerError({ key, message: failure instanceof Error ? failure.message : "Couldn't check your answer. Try again." });
      }
    } finally {
      pending.current = false;
      if (mounted.current) setSending(null);
    }
  }

  // Counts a right retry as done straight away, even before "Next" takes it off the screen.
  const clearedOnScreen = Object.values(attempts).filter((attempt) => attempt.result.cleared).length;
  const remaining = data ? Math.max(0, data.total - clearedOnScreen) : 0;
  // A question answered here, right or wrong, isn't due anymore: a wrong retry pushes it back.
  // It stays on screen with its result until the list is loaded again.
  const dueNow = (data?.topics ?? []).reduce(
    (sum, topic) => sum + topic.questions.filter((question) => question.due && !attempts[keyOf(question)]).length, 0);
  const shown: Filter = filter ?? 'all';
  const shownTopics = (data?.topics ?? [])
    .map((topic) => ({ ...topic, questions: shown === 'due' ? topic.questions.filter((question) => question.due) : topic.questions }))
    .filter((topic) => topic.questions.length > 0);

  // One question card: its video link, the options (marked once answered) and the result.
  function renderQuestion(question: MissedQuestion) {
    const key = keyOf(question);
    const attempt = attempts[key];
    const result = attempt?.result;
    const checking = sending?.key === key;
    const titleId = `missed-${question.youtubeId}-${question.questionIndex}`;
    return (
      <Card
        key={key}
        ref={(element: HTMLDivElement | null) => { if (element) cards.current.set(key, element); else cards.current.delete(key); }}
        tabIndex={-1}
        role="group"
        aria-labelledby={titleId}
        className="missed-question min-w-0 outline-none focus-visible:ring-2 focus-visible:ring-ring/40"
      >
        <CardHeader className="gap-1">
          <button
            type="button"
            className="cursor-pointer text-left text-sm font-medium break-words text-muted-foreground underline-offset-4 hover:text-primary hover:underline"
            title="Watch in your feed"
            onClick={() => onOpenVideo({ youtubeId: question.youtubeId, title: question.videoTitle, creator: question.creator })}
          >
            {question.videoTitle}
          </button>
          <p id={titleId} className="font-medium break-words">{question.question}</p>
          <p className="flex flex-wrap items-center gap-x-2 gap-y-1 text-xs text-muted-foreground">
            <span>Missed on <time dateTime={question.missedAt}>{new Date(question.missedAt).toLocaleDateString()}</time></span>
            {/* In "All", say which ones are due; a not-due one says when it comes back. */}
            {!result && (question.due
              ? shown === 'all' && <Badge variant="secondary">Due now</Badge>
              : comesBackLabel(question.dueAt) && (
                <span className="inline-flex items-center gap-1">
                  <Clock aria-hidden="true" className="size-3" />
                  Comes back <time dateTime={question.dueAt}>{comesBackLabel(question.dueAt)}</time>
                </span>
              ))}
          </p>
        </CardHeader>
        <CardContent className="space-y-3">
          <div className="grid gap-2 sm:grid-cols-2">
            {question.options.map((option, index) => {
              const isAnswer = result !== undefined && index === result.answerIndex;
              const isChoice = attempt?.choice === index || (checking && sending.choice === index);
              const isFirst = index === question.yourChoice;
              return (
                <button
                  key={index}
                  type="button"
                  className={cn(
                    'missed-option flex flex-wrap cursor-pointer items-start gap-2 rounded-md border px-3 py-2 text-left text-sm transition-colors duration-150 hover:bg-accent disabled:cursor-default',
                    isAnswer && 'border-success bg-success-soft hover:bg-success-soft',
                    result && isChoice && !isAnswer && 'border-destructive bg-destructive-soft hover:bg-destructive-soft',
                    result && !isAnswer && !isChoice && 'text-muted-foreground hover:bg-transparent',
                  )}
                  aria-pressed={isChoice}
                  // Off while any retry is sending, so a double click can't send two answers.
                  disabled={sending !== null || result !== undefined}
                  onClick={() => void answer(question, index)}
                >
                  {checking && isChoice && <Loader2 aria-label="Checking" className="mt-0.5 size-4 shrink-0 animate-spin" />}
                  {isAnswer && <CheckCircle2 aria-label="Correct answer" className="mt-0.5 size-4 shrink-0 text-success" />}
                  {result && isChoice && !isAnswer && <XCircle aria-label="Your retry" className="mt-0.5 size-4 shrink-0 text-destructive" />}
                  <span className="min-w-[7rem] flex-1 break-words">{option}</span>
                  {isFirst && <Badge variant="outline" className="shrink-0">Your first answer</Badge>}
                </button>
              );
            })}
          </div>
          {answerError?.key === key && <p role="alert" className="text-sm text-destructive">{answerError.message}</p>}
          <div role="status" className="text-sm text-muted-foreground">
            {result && (
              <p>
                <strong className={result.correct ? 'text-success' : 'text-destructive'}>
                  {result.cleared ? 'Cleared. ' : result.correct ? 'Correct. ' : 'Not quite. '}
                </strong>
                {result.explanation}
                {!result.correct && (comesBack(result.dueAt)
                  ? ` This one stays on your list and comes back in your feed ${comesBack(result.dueAt)}.`
                  : ' This one stays on your list, so you can try it again later.')}
              </p>
            )}
          </div>
          {result?.cleared && (
            <Button size="sm" onClick={() => next(key)}>Next</Button>
          )}
        </CardContent>
      </Card>
    );
  }

  return (
    <section aria-label="Review what you missed" className="missed-questions space-y-4">
      <p ref={listTop} tabIndex={-1} className="text-sm text-muted-foreground outline-none">
        Questions you got wrong the first time. Get one right to clear it. Retries don't change your points.
      </p>
      {error && (
        <Alert role="alert" variant="destructive">
          <CircleAlert aria-hidden="true" />
          <span>{error}</span>
          <Button variant="outline" size="sm" disabled={loading} onClick={() => setRetry((value) => value + 1)}>
            <RotateCcw aria-hidden="true" />Retry
          </Button>
        </Alert>
      )}
      {message && <p role="status" className="text-sm text-primary">{message}</p>}
      {loading && <p role="status" className="flex items-center gap-2 text-sm"><Loader2 aria-hidden="true" className="size-4 animate-spin" />Loading your missed questions...</p>}
      {!loading && data && (
        <>
          <div className="grid grid-cols-2 gap-3 lg:grid-cols-4" aria-label="Review totals">
            <StatTile icon={<RotateCcw />} label="To review" value={remaining} hint={remaining === 1 ? 'question' : 'questions'} />
            <StatTile icon={<Clock />} label="Due now" value={dueNow} />
            <StatTile icon={<Layers />} label="Topics" value={data.topics.length} />
            {clearedOnScreen > 0 && <StatTile icon={<CheckCircle2 />} label="Cleared" value={clearedOnScreen} hint="press Next to move on" />}
          </div>
          {data.topics.length > 0 && (
            <div role="group" aria-label="Show questions" className="flex flex-wrap gap-1">
              {([['due', `Due now (${dueNow})`], ['all', `All (${remaining})`]] as [Filter, string][]).map(([key, text]) => (
                <Button
                  key={key}
                  size="sm"
                  variant={shown === key ? 'secondary' : 'ghost'}
                  aria-pressed={shown === key}
                  className={cn('rounded-full', shown === key && 'bg-primary-soft text-primary ring-1 ring-primary hover:bg-primary-soft')}
                  onClick={() => setFilter(key)}
                >
                  {text}
                </Button>
              ))}
            </div>
          )}
          {data.topics.length === 0 ? (
            <p className="rounded-xl border p-6 text-sm text-muted-foreground">
              Nothing to review. Questions you miss in the feed's quizzes show up here.
            </p>
          ) : shownTopics.length === 0 ? (
            <div className="space-y-3 rounded-xl border p-6 text-sm text-muted-foreground">
              <p>Nothing is due right now. The rest come back on their own, in the feed and here.</p>
              <Button variant="outline" size="sm" onClick={() => setFilter('all')}>Show all {remaining}</Button>
            </div>
          ) : (
            shownTopics.map((topic) => {
              const headingId = `missed-topic-${topic.topicId}`;
              return (
                <section key={topic.topicId} aria-labelledby={headingId} className="space-y-3">
                  <h3 id={headingId} className="flex items-center gap-2 text-base font-semibold">
                    <span className="min-w-0 break-words">{topic.subject ? `${topic.topic} · ${topic.subject}` : topic.topic}</span>
                    <Badge variant="secondary">{topic.questions.length}</Badge>
                  </h3>
                  <div className="grid gap-3 lg:grid-cols-2">{topic.questions.map(renderQuestion)}</div>
                </section>
              );
            })
          )}
        </>
      )}
    </section>
  );
}
