import { memo } from 'react';
import { BookOpen, ExternalLink } from 'lucide-react';
import type { Reading } from '../api/readings';

// Wikipedia's text is shared under this license, which lets us show it as long as we credit
// Wikipedia, link the license and say we changed it (we show only the opening, shortened).
const LICENSE_URL = 'https://creativecommons.org/licenses/by-sa/4.0/';

interface Props {
  reading: Reading;
}

/** The card's element id. Topic ids are numbers, so it's always a safe id. */
export function readingCardId(topicId: number) {
  return `reading-${topicId}`;
}

/**
 * A Quick read in the feed: the opening of the topic's Wikipedia article, as tall as a video card
 * so scrolling and snapping work the same.
 */
function ReadingCard({ reading }: Props) {
  const titleId = `${readingCardId(reading.topicId)}-title`;
  return (
    <article
      id={readingCardId(reading.topicId)}
      aria-labelledby={titleId}
      className="video-card reading-card mx-auto flex h-full w-full max-w-3xl shrink-0 flex-col justify-center gap-4 px-4 py-4 sm:px-6"
    >
      {/* reading-scroll: on a short screen the text can be taller than the card. FeedPage's ↓/↑
          scroll it first and only then move to the next card. */}
      <section className="reading-scroll flex max-h-full flex-col gap-4 overflow-y-auto rounded-xl border bg-card p-6 shadow-2xl sm:p-8">
        <div className="flex flex-wrap items-center gap-2 text-sm text-muted-foreground">
          <span className="flex items-center gap-1.5 font-medium text-primary">
            <BookOpen aria-hidden="true" className="size-4" />
            Quick read
          </span>
          <span className="rounded-full border bg-secondary px-2.5 py-0.5 text-xs font-medium text-secondary-foreground">{reading.topicName}</span>
        </div>
        {/* From Wikipedia, which anyone can edit. Plain JSX text only; never dangerouslySetInnerHTML. */}
        <h2 id={titleId} className="text-xl font-semibold sm:text-2xl">
          {reading.title}
        </h2>
        <div className="reading-text flex flex-col gap-3 text-base leading-relaxed">
          {reading.extract.split('\n\n').map((paragraph, i) => (
            <p key={i}>{paragraph}</p>
          ))}
        </div>
        <footer className="flex flex-wrap items-center justify-between gap-3 border-t pt-4 text-xs text-muted-foreground">
          <p>
            From Wikipedia, shortened. Text available under{' '}
            <a href={LICENSE_URL} target="_blank" rel="noopener noreferrer license" className="underline underline-offset-2 hover:text-foreground">
              CC BY-SA 4.0
            </a>
            .
          </p>
          <a
            href={reading.url}
            // noopener + noreferrer: the new tab can't reach back into BrainFeed (reverse tabnabbing).
            target="_blank"
            rel="noopener noreferrer"
            aria-label={`Read “${reading.title}” on Wikipedia (opens in a new tab)`}
            className="inline-flex items-center gap-1.5 rounded-md px-2 py-1 font-medium text-foreground transition-colors duration-150 hover:bg-accent"
          >
            <ExternalLink aria-hidden="true" className="size-3.5" />
            Read the full article
          </a>
        </footer>
      </section>
    </article>
  );
}

export default memo(ReadingCard);
