import { useState } from 'react';
import { RotateCw } from 'lucide-react';
import { prefersReducedMotion } from '@/lib/motion';
import { cn } from '@/lib/utils';

interface Props {
  front: string;
  back: string;
  flipped: boolean;
  onFlip: () => void;
  /** Read out with the card, e.g. "Card 2 of 6". */
  label?: string;
  className?: string;
}

/**
 * One flashcard: the front (a term or question) turns over to the back (its meaning or answer).
 * It's a real button, so Space and Enter flip it from the keyboard, and the side that's showing is
 * announced through a live region. With "reduce motion" on, the side just changes instead of the
 * 3D turn. Both sides were written by an LLM: plain JSX text only, never dangerouslySetInnerHTML.
 */
export default function FlipCard({ front, back, flipped, onFlip, label, className }: Props) {
  // Read once: the setting rarely changes while a card is on screen.
  const [still] = useState(prefersReducedMotion);
  const face = 'flex flex-col items-center justify-center gap-2 rounded-xl border bg-card p-5 text-center shadow-sm';

  return (
    <div className={cn('flashcard flex flex-col gap-1', className)}>
      <button
        type="button"
        className="flashcard-button group w-full cursor-pointer rounded-xl text-left [perspective:1200px] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
        aria-pressed={flipped}
        aria-label={`${label ? `${label}. ` : ''}${flipped ? `Back: ${back}` : `Front: ${front}`}. Press to flip.`}
        onClick={onFlip}
      >
        {still ? (
          <div className={cn(face, 'min-h-40')}>
            <Side kind={flipped ? 'Back' : 'Front'} text={flipped ? back : front} />
          </div>
        ) : (
          <div
            className={cn(
              'relative grid min-h-40 transition-transform duration-500 [transform-style:preserve-3d]',
              flipped && '[transform:rotateY(180deg)]',
            )}
          >
            {/* Both sides sit in the same grid cell, so the card is as tall as the longer one. */}
            <div className={cn(face, 'col-start-1 row-start-1 [backface-visibility:hidden]')} aria-hidden="true">
              <Side kind="Front" text={front} />
            </div>
            <div
              className={cn(face, 'col-start-1 row-start-1 [backface-visibility:hidden] [transform:rotateY(180deg)]')}
              aria-hidden="true"
            >
              <Side kind="Back" text={back} />
            </div>
          </div>
        )}
      </button>
      {/* Announces the new side after a flip; empty at first so nothing is read on load. */}
      <p className="sr-only" aria-live="polite">
        {flipped ? `Back: ${back}` : ''}
      </p>
    </div>
  );
}

// The words on one side, with a small label saying which side it is.
function Side({ kind, text }: { kind: 'Front' | 'Back'; text: string }) {
  return (
    <>
      <span className="text-xs font-medium tracking-wide text-muted-foreground uppercase">{kind}</span>
      <span className={cn('leading-relaxed', kind === 'Front' ? 'text-lg font-semibold' : 'text-base')}>{text}</span>
      <span className="mt-1 flex items-center gap-1 text-xs text-muted-foreground">
        <RotateCw aria-hidden="true" className="size-3" />
        Flip
      </span>
    </>
  );
}
