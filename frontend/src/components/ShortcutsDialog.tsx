import { Dialog } from '@/components/ui/dialog';
import { SHORTCUT_LIST } from '@/lib/feedShortcuts';

interface Props {
  open: boolean;
  onClose: () => void;
}

/** The feed's keyboard shortcuts, opened with "?" or the keyboard button beside the feed. */
export default function ShortcutsDialog({ open, onClose }: Props) {
  return (
    <Dialog
      open={open}
      onClose={onClose}
      title="Keyboard shortcuts"
      description="They work on the card in view, and never while you're typing or a menu is open."
    >
      <dl className="grid grid-cols-[auto_1fr] items-center gap-x-4 gap-y-2 text-sm">
        {SHORTCUT_LIST.map(({ keys, does }) => (
          <div key={does} className="contents">
            <dt className="flex gap-1">
              {keys.map((key, index) => (
                <span key={key} className="flex items-center gap-1">
                  {index > 0 && <span className="text-xs text-muted-foreground">or</span>}
                  <kbd className="min-w-7 rounded-md border bg-muted px-1.5 py-0.5 text-center font-mono text-xs font-semibold">{key}</kbd>
                </span>
              ))}
            </dt>
            <dd>{does}</dd>
          </div>
        ))}
      </dl>
      <p className="text-xs text-muted-foreground">Liking works for guests too. Saving needs an account.</p>
    </Dialog>
  );
}
