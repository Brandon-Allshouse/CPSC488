import { useEffect, useId, useRef, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { X } from 'lucide-react';
import { Button } from '@/components/ui/button';
import { useStableCallback } from '@/lib/useStableCallback';
import { cn } from '@/lib/utils';

// Everything Tab can land on inside the dialog.
const FOCUSABLE =
  'a[href], button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])';

interface Props {
  open: boolean;
  onClose: () => void;
  title: string;
  description?: string;
  children: ReactNode;
  className?: string;
}

/**
 * A modal dialog in the style of shadcn/ui's, without a new dependency. While it's open, Tab and
 * Shift+Tab stay inside it, Escape or a click on the dimmed page closes it, and focus goes back to
 * whatever had it before (WAI-ARIA dialog pattern). aria-modal tells screen readers the page
 * behind it is out of reach, and the feed's shortcuts stay off while it's open.
 */
export function Dialog({ open, onClose, title, description, children, className }: Props) {
  const panelRef = useRef<HTMLDivElement>(null);
  const titleId = useId();
  const descriptionId = useId();
  // Stable, so a parent re-render doesn't run the effect again and move focus around.
  const close = useStableCallback(onClose);

  useEffect(() => {
    if (!open) return;
    const opener = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    const panel = panelRef.current;
    (panel?.querySelector<HTMLElement>(FOCUSABLE) ?? panel)?.focus();

    function handleKeyDown(event: KeyboardEvent) {
      if (!panel) return;
      if (event.key === 'Escape') {
        event.preventDefault();
        close();
        return;
      }
      if (event.key !== 'Tab') return;
      const items = [...panel.querySelectorAll<HTMLElement>(FOCUSABLE)];
      const first = items[0];
      const last = items[items.length - 1];
      const inside = panel.contains(document.activeElement);
      if (!first) {
        event.preventDefault();
      } else if (event.shiftKey && (!inside || document.activeElement === first)) {
        event.preventDefault();
        last.focus();
      } else if (!event.shiftKey && (!inside || document.activeElement === last)) {
        event.preventDefault();
        first.focus();
      }
    }
    document.addEventListener('keydown', handleKeyDown);
    return () => {
      document.removeEventListener('keydown', handleKeyDown);
      opener?.focus();
    };
  }, [open]);

  if (!open) return null;
  return createPortal(
    <div
      data-slot="dialog-overlay"
      className="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4 animate-fade-in-up motion-reduce:animate-none"
      // Only a press on the dimmed page itself closes it, not one that started inside the panel.
      onMouseDown={(event) => { if (event.target === event.currentTarget) close(); }}
    >
      <div
        ref={panelRef}
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
        aria-describedby={description ? descriptionId : undefined}
        tabIndex={-1}
        data-slot="dialog-content"
        className={cn(
          'flex max-h-[85dvh] w-full max-w-md flex-col gap-4 overflow-y-auto rounded-xl border bg-popover p-6 text-popover-foreground shadow-xl outline-none',
          className,
        )}
      >
        <div className="flex items-start justify-between gap-4">
          <h2 id={titleId} className="text-lg font-semibold">{title}</h2>
          <Button type="button" size="icon" variant="ghost" className="-mt-1 -mr-2 size-8" aria-label="Close" onClick={close}>
            <X aria-hidden="true" className="size-4" />
          </Button>
        </div>
        {description && <p id={descriptionId} className="-mt-2 text-sm text-muted-foreground">{description}</p>}
        {children}
      </div>
    </div>,
    document.body,
  );
}
