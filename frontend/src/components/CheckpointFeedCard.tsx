import { memo, useRef, useState } from 'react';
import { Loader2, Target } from 'lucide-react';
import { isSessionExpired, messageFromServer } from '../api/client';
import { startCheckpoint, type Checkpoint, type TopicMastery } from '../api/mastery';
import CheckpointStepper from './CheckpointStepper';

interface Props {
  /** A topic whose checkpoint is ready (or already open). */
  topic: TopicMastery;
}

/** The card's element id. Topic ids are numbers, so it's always a safe id. */
export function checkpointCardId(topic: TopicMastery) {
  return `checkpoint-${topic.topicId}`;
}

/**
 * "Checkpoint ready" in the feed, for a signed-in user with a topic checkpoint unlocked. The
 * checkpoint runs right here, one question at a time. As tall as a video card, so scrolling and
 * snapping work the same; its contents scroll inside on a short screen.
 */
function CheckpointFeedCard({ topic }: Props) {
  const [checkpoint, setCheckpoint] = useState<Checkpoint | null>(null);
  const [starting, setStarting] = useState(false);
  const [note, setNote] = useState<string | null>(null);
  const [closed, setClosed] = useState(false);
  const pending = useRef(false);
  const titleId = `${checkpointCardId(topic)}-title`;
  const next = topic.nextLevel ?? topic.level + 1;

  async function start() {
    if (pending.current) return;
    pending.current = true;
    setStarting(true);
    setNote(null);
    try {
      setCheckpoint((await startCheckpoint(topic.topicId)).checkpoint);
    } catch (err) {
      setNote(isSessionExpired(err)
        ? 'Your session ended. Log in again to take checkpoints.'
        : messageFromServer(err) ?? "Couldn't start the checkpoint. Try again.");
    } finally {
      pending.current = false;
      setStarting(false);
    }
  }

  return (
    <article
      id={checkpointCardId(topic)}
      aria-labelledby={titleId}
      className="video-card checkpoint-feed-card mx-auto flex h-full w-full max-w-3xl shrink-0 flex-col justify-center gap-4 px-4 py-4 sm:px-6"
    >
      {/* video-panel-scroll: the feed's ↓/↑ keys scroll this first when it doesn't fit. */}
      <section className="video-panel-scroll flex max-h-full flex-col gap-4 overflow-y-auto overscroll-contain rounded-xl border bg-card p-6 shadow-2xl sm:p-8">
        <div className="flex flex-wrap items-center gap-2 text-sm text-muted-foreground">
          <span className="flex items-center gap-1.5 rounded-full bg-primary-soft px-2.5 py-0.5 font-medium text-primary">
            <Target aria-hidden="true" className="size-4" />
            Checkpoint
          </span>
          <span className="text-xs">{`Level ${topic.level} → ${next}`}</span>
        </div>
        {/* Topic names can be typed by users: plain JSX text only. */}
        <h2 id={titleId} className="text-xl font-semibold break-words">{`Checkpoint ready: ${topic.topic}`}</h2>
        {checkpoint && !closed ? (
          <CheckpointStepper checkpoint={checkpoint} onClose={() => setClosed(true)} closeLabel="Done" />
        ) : closed ? (
          <p className="text-sm text-muted-foreground" role="status">
            Your levels are on Your videos → Mastery. Scroll on for more videos.
          </p>
        ) : (
          <>
            <p className="text-sm text-muted-foreground">
              {topic.status === 'open'
                ? `Your ${topic.topic} checkpoint is still open. Pick up where you left off.`
                : `5 questions from ${topic.topic} videos you've watched. Get 4 right to reach level ${next}. It doesn't change your points.`}
            </p>
            <div>
              <button
                type="button"
                className="inline-flex cursor-pointer items-center gap-1.5 rounded-md bg-primary px-4 py-2 text-sm font-medium text-primary-foreground transition-colors duration-150 hover:bg-primary/90 disabled:cursor-default disabled:opacity-60"
                disabled={starting}
                onClick={() => void start()}
              >
                {starting ? <Loader2 aria-hidden="true" className="size-4 animate-spin" /> : <Target aria-hidden="true" className="size-4" />}
                {topic.status === 'open' ? 'Continue checkpoint' : 'Take checkpoint'}
              </button>
            </div>
            {note && <p className="text-sm text-destructive" role="alert">{note}</p>}
          </>
        )}
      </section>
    </article>
  );
}

export default memo(CheckpointFeedCard);
