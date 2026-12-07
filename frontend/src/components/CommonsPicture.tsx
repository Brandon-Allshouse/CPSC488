import { useState } from 'react';
import type { ReadingImage } from '../api/readings';

interface Props {
  image: ReadingImage;
  /** What the picture shows; the reading's title. */
  alt: string;
  /** "large" on a Quick read card, "small" on a Flashcards card. */
  size?: 'large' | 'small';
}

/**
 * A Quick read's picture from Wikimedia Commons, with the credit its license asks for: who made
 * it, the license, and a link to the file's Commons page (which has the full details).
 *
 * The browser loads it straight from upload.wikimedia.org. referrerPolicy="no-referrer" means
 * Wikimedia isn't told which BrainFeed page asked for it, and loading="lazy" only fetches it when
 * the card is near the screen. The box has a fixed height and the picture is fitted inside it, so
 * nothing jumps when it loads. If it can't load, the whole figure (picture and credit) goes away.
 */
export default function CommonsPicture({ image, alt, size = 'large' }: Props) {
  const [failed, setFailed] = useState(false);
  if (failed) return null;
  const box = size === 'large' ? 'h-40 sm:h-56' : 'h-24 sm:h-28';
  return (
    <figure className="flex flex-col gap-1.5">
      <div className={`${box} w-full overflow-hidden rounded-lg bg-muted`}>
        <img
          src={image.url}
          width={image.width}
          height={image.height}
          alt={alt}
          loading="lazy"
          decoding="async"
          referrerPolicy="no-referrer"
          onError={() => setFailed(true)}
          className="h-full w-full object-contain"
        />
      </div>
      {/* Artist, license and file name come from Commons: plain JSX text only. */}
      <figcaption className="text-xs text-muted-foreground">
        Picture: {image.artist ?? 'see the file page for the author'}, {image.license}, from{' '}
        <a
          href={image.filePage}
          target="_blank"
          rel="noopener noreferrer"
          className="underline underline-offset-2 hover:text-foreground"
        >
          Wikimedia Commons
          <span className="sr-only"> (opens in a new tab)</span>
        </a>
      </figcaption>
    </figure>
  );
}
