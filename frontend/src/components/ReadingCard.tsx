import { memo } from 'react';
import { BookOpen, ExternalLink } from 'lucide-react';
import type { Reading, ReadingSourceId } from '../api/readings';
import CommonsPicture from './CommonsPicture';

interface Props {
  reading: Reading;
}

// What the card's link opens, in each source's words.
const LINK_TEXT: Record<ReadingSourceId, string> = {
  wikipedia: 'Read the full article',
  wikibooks: 'Read it in the book',
  wikiversity: 'Read the full lesson',
  arxiv: 'Read the paper',
  openalex: 'See the work',
};

/** The card's element id. Reading ids are numbers, so it's always a safe id. */
export function readingCardId(readingId: number) {
  return `reading-${readingId}`;
}

/**
 * The credit line each source's license asks for. The wikis are CC BY-SA: credit the site, link
 * the license and say we changed the text (we show only the opening, shortened). arXiv abstracts
 * are CC0, which asks for nothing, but we still name arXiv and thank it the way its API page asks.
 * An OpenAlex abstract is under its own work's license (CC BY, CC BY-SA, CC0 or public domain),
 * so it names the authors and year, and says where we found it.
 */
function Credit({ reading }: Props) {
  const license = (
    <a href={reading.licenseUrl} target="_blank" rel="noopener noreferrer license" className="underline underline-offset-2 hover:text-foreground">
      {reading.license}
    </a>
  );
  if (reading.source === 'openalex') {
    const year = typeof reading.year === 'number' ? ` (${reading.year})` : '';
    return (
      <p>
        Abstract by {reading.authors ?? 'the authors'}
        {year}, shortened. Shared under {license}. Found through OpenAlex.
      </p>
    );
  }
  if (reading.source === 'arxiv') {
    return (
      <p>
        Paper abstract from arXiv, shortened. Shared under {license}. Thank you to arXiv for use of its open access
        interoperability.
      </p>
    );
  }
  return (
    <p>
      From {reading.sourceName}, shortened. Text available under {license}.
    </p>
  );
}

/**
 * A Quick read in the feed: the opening of a Wikipedia article, a Wikibooks or Wikiversity page
 * (with its lead picture from Wikimedia Commons when it has a free one), or an arXiv or OpenAlex
 * abstract, as tall as a video card so scrolling and snapping work the same.
 */
function ReadingCard({ reading }: Props) {
  const titleId = `${readingCardId(reading.id)}-title`;
  return (
    <article
      id={readingCardId(reading.id)}
      aria-labelledby={titleId}
      className="video-card reading-card mx-auto flex h-full w-full max-w-3xl shrink-0 flex-col justify-center gap-4 px-4 py-4 sm:px-6"
    >
      {/* reading-scroll: on a short screen the text can be taller than the card. FeedPage's ↓/↑
          scroll it first and only then move to the next card. */}
      <section className="reading-scroll flex max-h-full flex-col gap-4 overflow-y-auto rounded-xl border bg-card p-6 shadow-2xl sm:p-8">
        <div className="flex flex-wrap items-center gap-2 text-sm text-muted-foreground">
          <span className="flex items-center gap-1.5 rounded-full bg-primary-soft px-2.5 py-0.5 font-medium text-primary">
            <BookOpen aria-hidden="true" className="size-4" />
            Quick read
          </span>
          <span className="text-xs font-medium">from {reading.sourceName}</span>
          <span className="rounded-full border bg-secondary px-2.5 py-0.5 text-xs font-medium text-secondary-foreground">{reading.topicName}</span>
        </div>
        {/* From a wiki or a paper. Plain JSX text only; never dangerouslySetInnerHTML. */}
        <h2 id={titleId} className="text-xl font-semibold sm:text-2xl">
          {reading.title}
        </h2>
        {reading.image && <CommonsPicture image={reading.image} alt={reading.title} />}
        <div className="reading-text flex flex-col gap-3 text-base leading-relaxed">
          {reading.extract.split('\n\n').map((paragraph, i) => (
            <p key={i}>{paragraph}</p>
          ))}
        </div>
        <footer className="flex flex-wrap items-center justify-between gap-3 border-t pt-4 text-xs text-muted-foreground">
          <Credit reading={reading} />
          <a
            href={reading.url}
            // noopener + noreferrer: the new tab can't reach back into BrainFeed (reverse tabnabbing).
            target="_blank"
            rel="noopener noreferrer"
            aria-label={`Read “${reading.title}” on ${reading.sourceName} (opens in a new tab)`}
            className="inline-flex items-center gap-1.5 rounded-md px-2 py-1 font-medium text-foreground transition-colors duration-150 hover:bg-accent"
          >
            <ExternalLink aria-hidden="true" className="size-3.5" />
            {LINK_TEXT[reading.source]}
          </a>
        </footer>
      </section>
    </article>
  );
}

export default memo(ReadingCard);
