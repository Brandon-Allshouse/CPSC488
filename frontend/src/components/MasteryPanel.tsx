import { useEffect, useRef, useState } from 'react';
import { ArrowLeft, CircleAlert, Clock, GraduationCap, Layers, Loader2, RotateCcw, Sparkles, Target } from 'lucide-react';
import { isSessionExpired, messageFromServer } from '../api/client';
import { fetchMastery, startCheckpoint, type Checkpoint, type MasteryOverview, type SubjectMastery, type TopicMastery } from '../api/mastery';
import CheckpointStepper from './CheckpointStepper';
import StatTile from './StatTile';
import { Alert } from '@/components/ui/alert';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { Card, CardContent, CardHeader } from '@/components/ui/card';
import { cn } from '@/lib/utils';

interface Props {
  onSessionExpired: () => void;
}

/**
 * "Mastery" on Your videos: a level from 1 to 5 in each topic you've answered quiz questions in,
 * grouped by subject, with progress toward the next checkpoint and a button to take it. The
 * checkpoint itself runs in place of the list. The parent keys this by account id.
 */
export default function MasteryPanel({ onSessionExpired }: Props) {
  const [data, setData] = useState<MasteryOverview | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [checkpoint, setCheckpoint] = useState<Checkpoint | null>(null);
  // The topic whose checkpoint is being started, and why the last start was refused.
  const [starting, setStarting] = useState<number | null>(null);
  const [startError, setStartError] = useState<{ topicId: number; message: string } | null>(null);
  const pending = useRef(false);
  const mounted = useRef(true);

  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; };
  }, []);

  // Loads the levels, and again each time `reload` is bumped. `cancelled` drops a replaced load.
  useEffect(() => {
    let cancelled = false;
    setLoading(true);
    setError(null);
    fetchMastery()
      .then((loaded) => { if (!cancelled) setData(loaded); })
      .catch((failure: unknown) => {
        if (cancelled) return;
        if (isSessionExpired(failure)) onSessionExpired();
        else setError(failure instanceof Error ? failure.message : 'Could not load your levels.');
      })
      .finally(() => { if (!cancelled) setLoading(false); });
    return () => { cancelled = true; };
  }, [reload]);

  // Starts (or picks up) a topic's checkpoint. One at a time.
  async function start(topicId: number) {
    if (pending.current) return;
    pending.current = true;
    setStarting(topicId);
    setStartError(null);
    try {
      const started = await startCheckpoint(topicId);
      if (mounted.current) setCheckpoint(started.checkpoint);
    } catch (failure) {
      if (!mounted.current) return;
      if (isSessionExpired(failure)) onSessionExpired();
      else setStartError({ topicId, message: messageFromServer(failure) ?? "Couldn't start the checkpoint. Try again." });
    } finally {
      pending.current = false;
      if (mounted.current) setStarting(null);
    }
  }

  // Back to the list, loaded again so a new level or wait shows.
  function closeCheckpoint() {
    setCheckpoint(null);
    setReload((n) => n + 1);
  }

  if (checkpoint) {
    return (
      <section aria-label="Checkpoint" className="mastery space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <h3 className="text-base font-semibold break-words">
            {`${checkpoint.topic}: level ${checkpoint.toLevel} checkpoint`}
          </h3>
          <Button variant="outline" size="sm" onClick={closeCheckpoint}>
            <ArrowLeft aria-hidden="true" />
            Back to Mastery
          </Button>
        </div>
        <Card>
          <CardContent className="pt-6">
            <CheckpointStepper
              checkpoint={checkpoint}
              onClose={closeCheckpoint}
              closeLabel="Back to Mastery"
              onSessionExpired={onSessionExpired}
            />
          </CardContent>
        </Card>
      </section>
    );
  }

  // One topic: its level, progress toward the next checkpoint, badges and the button.
  function renderTopic(topic: TopicMastery, label: string, maxLevel: number) {
    const headingId = `mastery-topic-${topic.topicId}`;
    const canStart = topic.status === 'ready' || topic.status === 'open';
    return (
      <li key={topic.topicId} className="mastery-topic flex flex-col gap-2 rounded-lg border p-3" aria-labelledby={headingId}>
        <div className="flex flex-wrap items-center gap-2">
          {/* Topic names can be typed by users: plain JSX text only. */}
          <p id={headingId} className="min-w-0 font-medium break-words">{label}</p>
          <LevelMeter level={topic.level} maxLevel={maxLevel} />
          <span className="text-sm text-muted-foreground">{`Level ${topic.level} of ${maxLevel}`}</span>
          <span className="ml-auto flex flex-wrap gap-1.5">
            {topic.needsPractice && (
              <Badge variant="outline" title="Nothing right or passed here in 3 weeks. Your level stays.">
                <Clock aria-hidden="true" />Needs practice
              </Badge>
            )}
            {topic.status === 'ready' && <Badge variant="success"><Sparkles aria-hidden="true" />Checkpoint ready</Badge>}
            {topic.status === 'top' && <Badge variant="secondary">Top level</Badge>}
          </span>
        </div>
        {topic.nextLevel !== null && (
          <div className="flex flex-col gap-1">
            <progress
              className="mastery-progress h-2 w-full overflow-hidden rounded-full [&::-moz-progress-bar]:bg-primary [&::-webkit-progress-bar]:bg-muted [&::-webkit-progress-value]:bg-primary"
              // Both counts toward the next checkpoint, each capped at what's needed, so the bar
              // only fills once both are there.
              value={Math.min(topic.rightAnswers, topic.rightNeeded) + Math.min(topic.videos, topic.videosNeeded)}
              max={topic.rightNeeded + topic.videosNeeded}
              aria-label={`Progress toward the level ${topic.nextLevel} checkpoint in ${topic.topic}`}
            />
            <p className="text-xs text-muted-foreground">
              {`${Math.min(topic.rightAnswers, topic.rightNeeded)} of ${topic.rightNeeded} right answers · ${Math.min(topic.videos, topic.videosNeeded)} of ${topic.videosNeeded} videos`}
            </p>
          </div>
        )}
        <div className="flex flex-wrap items-center justify-between gap-2">
          <p className="text-sm text-muted-foreground">{topic.hint}</p>
          {canStart && (
            <Button size="sm" disabled={starting !== null} onClick={() => void start(topic.topicId)}>
              {starting === topic.topicId ? <Loader2 aria-hidden="true" className="animate-spin" /> : <Target aria-hidden="true" />}
              {topic.status === 'open' ? 'Continue checkpoint' : 'Take checkpoint'}
            </Button>
          )}
        </div>
        {startError?.topicId === topic.topicId && <p role="alert" className="text-sm text-destructive">{startError.message}</p>}
      </li>
    );
  }

  function renderSubject(subject: SubjectMastery, maxLevel: number) {
    const headingId = `mastery-subject-${subject.subjectId}`;
    const rollup = subject.topics.length > 0
      ? `${subject.topicsAtLevelTwo} of ${subject.topics.length} ${subject.topics.length === 1 ? 'topic' : 'topics'} at level 2 or higher`
      : undefined;
    return (
      <Card key={subject.subjectId} role="region" aria-labelledby={headingId} className="mastery-subject">
        <CardHeader className="gap-1">
          <h3 id={headingId} className="text-lg font-semibold break-words">{subject.subject}</h3>
          {rollup && <p className="text-sm text-muted-foreground">{rollup}</p>}
        </CardHeader>
        <CardContent>
          <ul className="flex flex-col gap-3">
            {/* Videos directly in the subject give it a level of its own. */}
            {subject.own && renderTopic(subject.own, `${subject.subject} (general)`, maxLevel)}
            {subject.topics.map((topic) => renderTopic(topic, topic.parent ? `${topic.topic} · ${topic.parent}` : topic.topic, maxLevel))}
          </ul>
        </CardContent>
      </Card>
    );
  }

  return (
    <section aria-label="Mastery" className="mastery space-y-4">
      <p className="text-sm text-muted-foreground">
        Your first right answer in a topic puts you at level 1. Keep answering quiz questions there to unlock a
        checkpoint: 5 questions from videos you've watched. Get 4 right to go up a level, up to level 5.
      </p>
      {error && (
        <Alert role="alert" variant="destructive">
          <CircleAlert aria-hidden="true" />
          <span>{error}</span>
          <Button variant="outline" size="sm" disabled={loading} onClick={() => setReload((n) => n + 1)}>
            <RotateCcw aria-hidden="true" />Try again
          </Button>
        </Alert>
      )}
      {loading && !data && (
        <p role="status" className="flex items-center gap-2 text-sm"><Loader2 aria-hidden="true" className="size-4 animate-spin" />Loading your levels...</p>
      )}
      {data && (
        <>
          <div className="grid grid-cols-2 gap-3 lg:grid-cols-4" aria-label="Mastery totals">
            <StatTile icon={<Layers />} label="Topics" value={data.summary.topics} hint="with a level" />
            <StatTile icon={<GraduationCap />} label="Level 2 or higher" value={data.summary.atLevelTwo} hint={data.summary.atLevelTwo === 1 ? 'topic' : 'topics'} />
            <StatTile icon={<Target />} label="Checkpoints ready" value={data.summary.ready} />
            <StatTile icon={<Clock />} label="Needs practice" value={data.summary.needsPractice} hint="quiet for 3 weeks" />
          </div>
          {data.openCheckpoint && (
            <Alert className="mastery-open">
              <Target aria-hidden="true" />
              <span>
                {`Your ${data.openCheckpoint.topic} checkpoint for level ${data.openCheckpoint.toLevel} is open until ${new Date(data.openCheckpoint.expiresAt).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' })}.`}
              </span>
              <Button size="sm" variant="outline" disabled={starting !== null} onClick={() => void start(data.openCheckpoint!.topicId)}>
                Continue
              </Button>
            </Alert>
          )}
          {data.subjects.length === 0 ? (
            <p className="rounded-xl border p-6 text-sm text-muted-foreground">
              No levels yet. Answer the quiz under any video in your feed; your first right answer in a topic puts you at level 1.
            </p>
          ) : (
            data.subjects.map((subject) => renderSubject(subject, data.maxLevel))
          )}
        </>
      )}
    </section>
  );
}

/** Five small blocks, filled up to the level. The text next to it says the same for screen readers. */
function LevelMeter({ level, maxLevel }: { level: number; maxLevel: number }) {
  return (
    <span className="mastery-level flex gap-0.5" aria-hidden="true">
      {Array.from({ length: maxLevel }, (_, i) => (
        <span key={i} className={cn('h-2.5 w-4 rounded-sm bg-muted', i < level && 'bg-primary')} />
      ))}
    </span>
  );
}
