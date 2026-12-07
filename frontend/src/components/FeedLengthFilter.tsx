import type { VideoLength } from '../api/feed';
import { LENGTH_OPTIONS } from '@/lib/feedLength';
import { cn } from '@/lib/utils';

interface Props {
  value: VideoLength;
  onChange: (length: VideoLength) => void;
}

// The feed's "Any / Shorts / Long" switch. Real radio buttons in a fieldset, so screen readers
// announce it as one group and the arrow keys move between the choices; they're only hidden
// visually, and the pill around each label shows which is picked and where focus is.
export default function FeedLengthFilter({ value, onChange }: Props) {
  return (
    <fieldset className="feed-length-filter flex items-center gap-2">
      <legend className="sr-only">Video length</legend>
      <span aria-hidden="true" className="text-xs font-medium text-muted-foreground">
        Length
      </span>
      <div className="inline-flex rounded-full border bg-card p-0.5 shadow-sm">
        {LENGTH_OPTIONS.map((option) => {
          const checked = option.value === value;
          return (
            <label
              key={option.value}
              title={option.hint}
              className={cn(
                'cursor-pointer rounded-full px-3 py-1 text-xs font-medium transition-colors duration-150 has-[:focus-visible]:ring-2 has-[:focus-visible]:ring-ring',
                checked ? 'bg-primary text-primary-foreground' : 'text-muted-foreground hover:bg-accent hover:text-foreground',
              )}
            >
              <input
                type="radio"
                name="feed-length"
                className="sr-only"
                value={option.value}
                checked={checked}
                onChange={() => onChange(option.value)}
              />
              {option.label}
              {/* the label says "Shorts"; this says what that means, for screen readers */}
              <span className="sr-only">. {option.hint}</span>
            </label>
          );
        })}
      </div>
    </fieldset>
  );
}
