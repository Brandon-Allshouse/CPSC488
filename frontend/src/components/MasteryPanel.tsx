import { useEffect, useRef, useState } from 'react';
import { ArrowLeft, Check, CircleAlert, Clock, GraduationCap, Layers, Loader2, RotateCcw, Sparkles, Target, Zap } from 'lucide-react';
import { isSessionExpired, messageFromServer } from '../api/client';
import {
  fetchMastery,
  startCheckpoint,
  startPlacement,
  type Checkpoint,
  type CheckpointKind,
  type MasteryOverview,
  type PlacementOffer,
  type SubjectMastery,
  type TopicMastery,
} from '../api/mastery';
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

// The placement list can be long for someone who follows whole subjects, so it starts short.
export const PLACEMENTS_SHOWN = 6;

/**
 * "Mastery" on Your videos: a level from 1 to 5 in each topic you've answered quiz questions in,
 * grouped by subject, with progress toward the next checkpoint and a button to take it, plus
 * placements ("Already know a topic?") for followed topics at level 0 or 1. A checkpoint or
 * placement runs in place of the list. The parent keys this by account id.
 */
export default function MasteryPanel({ onSessionExpired }: Props) {
  const [data, setData] = useState<MasteryOverview | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [reload, setReload] = useState(0);
  const [checkpoint, setCheckpoint] = useState<Checkpoint | null>(null);
  // The topic whose checkpoint is being started, and why the last start was refused.
  const [starting, setStarting] = useState<number | null>(null);
  const [startError, setStartError] = useState<{ topicId: number; kind: CheckpointKind; message: string } | null>(null);
  const [allPlacements, setAllPlacements] = useState(false);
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

  // Starts (or picks up) a topic's checkpoint or placement. One at a time.
  async function start(topicId: number, kind: CheckpointKind = 'level') {
    if (pending.current) return;
    pending.current = true;
    setStarting(topicId);
    setStartError(null);
    try {
      const started = await (kind === 'placement' ? startPlacement(topicId) : startCheckpoint(topicId));
      if (mounted.current) setCheckpoint(started.checkpoint);
    } catch (failure) {
      if (!mounted.current) return;
      const fallback = kind === 'placement' ? "Couldn't start the placement. Try again." : "Couldn't start the checkpoint. Try again.";
      if (isSessionExpired(failure)) onSessionExpired();
      else setStartError({ topicId, kind, message: messageFromServer(failure) ?? fallback });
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
      <section aria-label={checkpoint.kind === 'placement' ? 'Placement' : 'Checkpoint'} className="mastery space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <h3 className="text-base font-semibold break-words">
            {checkpoint.kind === 'placement'
              ? `${checkpoint.topic}: placement for level ${checkpoint.toLevel}`
              : `${checkpoint.topic}: level ${checkpoint.toLevel} checkpoint`}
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
              // Right answers only. Mixing in the video count made a bar a third full with no
              // right answers yet, so the videos are a line of text under it instead.
              value={Math.min(topic.rightAnswers, topic.rightNeeded)}
              max={topic.rightNeeded}
              aria-label={`Right answers toward the level ${topic.nextLevel} checkpoint in ${topic.topic}`}
            />
            <p className="flex flex-wrap items-center gap-x-3 gap-y-0.5 text-xs text-muted-foreground">
              <span>{`${Math.min(topic.rightAnswers, topic.rightNeeded)} of ${topic.rightNeeded} right answers`}</span>
              <span className={cn('mastery-videos inline-flex items-center gap-1', topic.videos >= topic.videosNeeded && 'text-success')}>
                {topic.videos >= topic.videosNeeded && <Check aria-hidden="true" className="size-3.5" />}
                {`Right answers in ${Math.min(topic.videos, topic.videosNeeded)} of ${topic.videosNeeded} videos`}
                {topic.videos >= topic.videosNeeded && <span className="sr-only"> (done)</span>}
              </span>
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
        {startError?.topicId === topic.topicId && startError.kind === 'level' && (
          <p role="alert" className="text-sm text-destructive">{startError.message}</p>
        )}
      </li>
    );
  }

  // One placement on offer: the topic, where it stands, what's missing and the button.
  function renderPlacement(placement: PlacementOffer) {
    const headingId = `mastery-placement-${placement.topicId}`;
    const label = placement.parent ? `${placement.topic} · ${placement.parent}` : placement.topic;
    return (
      <li key={placement.topicId} className="mastery-placement flex flex-col gap-2 rounded-lg border p-3" aria-labelledby={headingId}>
        <div className="flex flex-wrap items-center gap-2">
          {/* Topic names can be typed by users: plain JSX text only. */}
          <p id={headingId} className="min-w-0 font-medium break-words">{label}</p>
          <span className="text-sm text-muted-foreground">{placement.subject}</span>
          <span className="ml-auto text-sm text-muted-foreground">{placement.level === 0 ? 'No level yet' : 'Level 1'}</span>
        </div>
        <div className="flex flex-wrap items-center justify-between gap-2">
          <p className="text-sm text-muted-foreground">{placement.hint}</p>
          {(placement.status === 'ready' || placement.status === 'open') && (
            <Button size="sm" variant="outline" disabled={starting !== null} onClick={() => void start(placement.topicId, 'placement')}>
              {starting === placement.topicId ? <Loader2 aria-hidden="true" className="animate-spin" /> : <Zap aria-hidden="true" />}
              {placement.status === 'open' ? 'Continue placement' : 'Take placement'}
            </Button>
          )}
        </div>
        {startError?.topicId === placement.topicId && startError.kind === 'placement' && (
          <p role="alert" className="text-sm text-destructive">{startError.message}</p>
        )}
      </li>
    );
  }

  function renderPlacements(placements: PlacementOffer[]) {
    // Ready and open ones first; the rest keep the catalog order.
    const order = (p: PlacementOffer) => (p.status === 'open' ? 0 : p.status === 'ready' ? 1 : 2);
    const sorted = [...placements].sort((a, b) => order(a) - order(b));
    const shown = allPlacements ? sorted : sorted.slice(0, PLACEMENTS_SHOWN);
    return (
      <Card role="region" aria-labelledby="mastery-placements-heading" className="mastery-placements">
        <CardHeader className="gap-1">
          <h3 id="mastery-placements-heading" className="text-lg font-semibold">Already know a topic?</h3>
          <p className="text-sm text-muted-foreground">
            Take a placement: 5 questions from videos in a topic you follow. Get 4 right to go straight to level 2.
            One try a day per topic, and it doesn't change your points.
          </p>
        </CardHeader>
        <CardContent className="flex flex-col gap-3">
          <ul className="flex flex-col gap-3">{shown.map(renderPlacement)}</ul>
          {sorted.length > PLACEMENTS_SHOWN && (
            <Button variant="ghost" size="sm" className="self-start" onClick={() => setAllPlacements((all) => !all)}>
              {allPlacements ? 'Show fewer' : `Show all ${sorted.length}`}
            </Button>
          )}
        </CardContent>
      </Card>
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
                {data.openCheckpoint.kind === 'placement'
                  ? `Your ${data.openCheckpoint.topic} placement is open until ${new Date(data.openCheckpoint.expiresAt).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' })}.`
                  : `Your ${data.openCheckpoint.topic} checkpoint for level ${data.openCheckpoint.toLevel} is open until ${new Date(data.openCheckpoint.expiresAt).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' })}.`}
              </span>
              <Button size="sm" variant="outline" disabled={starting !== null} onClick={() => void start(data.openCheckpoint!.topicId, data.openCheckpoint!.kind)}>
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
          {data.placements.length > 0 && renderPlacements(data.placements)}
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
