// Small building blocks shared by the admin page's sections.
import { type FormEvent, type ReactNode, useState } from 'react';
import { KeyRound, Search } from 'lucide-react';
import { ADMIN_SEARCH_LIMIT } from '../../api/admin';
import { cn } from '@/lib/utils';
import { MAX_ADMIN_REASON, MAX_ADMIN_SEARCH } from '../../validation';
import { Button } from '@/components/ui/button';
import { Card, CardContent, CardDescription, CardHeader } from '@/components/ui/card';
import { Input } from '@/components/ui/input';
import { Table, TableCell, TableRow } from '@/components/ui/table';
import { formatDate } from './adminLabels';

// What each reason form says: the words for its label and its confirm button.
const VERBS = {
  ban: ['banning', 'Confirm ban'],
  remove: ['removing', 'Confirm removal'],
  rewrite: ['rewriting the quiz for', 'Confirm rewrite'],
  dismiss: ['dismissing the reports on', 'Confirm dismiss'],
  hide: ['hiding the Quick read for', 'Confirm hide'],
  hidePicture: ['hiding the picture on', 'Confirm hide'],
  rewriteCards: ['rewriting the flashcards for', 'Confirm rewrite'],
  rewriteQuickChecks: ['rewriting the Quick check questions for', 'Confirm rewrite'],
} as const;

// Asks for the reason before a ban goes through, so a stray click can't ban anyone and the
// admin log always says why.
export function BanReasonForm({ label, onConfirm, onCancel, verb = 'ban' }: {
  label: string;
  onConfirm: (reason: string) => Promise<void>;
  onCancel: () => void;
  /** 'remove' for AI topics, which are removed rather than banned, and so on */
  verb?: keyof typeof VERBS;
}) {
  const [verbing, confirmLabel] = VERBS[verb];
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);

  // Sends the reason. onConfirm (runAction) shows any error itself, so this only tracks busy.
  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    try {
      await onConfirm(reason.trim());
    } finally {
      setBusy(false);
    }
  }

  return (
    <form className="admin-ban-form flex min-w-64 animate-fade-in-up items-center gap-2" onSubmit={submit}>
      <Input
        aria-label={`Reason for ${verbing} ${label}`}
        placeholder="Reason"
        className="h-8"
        value={reason}
        maxLength={MAX_ADMIN_REASON}
        onChange={(e) => setReason(e.target.value)}
        autoFocus
      />
      <Button type="submit" size="sm" variant="destructive" disabled={busy || reason.trim() === ''}>
        {confirmLabel}
      </Button>
      <Button size="sm" variant="ghost" onClick={onCancel}>
        Cancel
      </Button>
    </form>
  );
}

// One boxed section of the page with a heading. role="region" + the heading make it a landmark
// screen reader users can jump to.
export function AdminSection({ id, title, description, icon, children }: {
  id: string;
  title: string;
  description?: string;
  icon: ReactNode;
  children: ReactNode;
}) {
  return (
    <Card role="region" aria-labelledby={id} className="admin-section">
      <CardHeader>
        <h2 id={id} className="flex items-center gap-2 text-lg [&_svg]:size-5 [&_svg]:text-muted-foreground">
          {icon}
          {title}
        </h2>
        {description && <CardDescription>{description}</CardDescription>}
      </CardHeader>
      <CardContent className="flex flex-col gap-4">{children}</CardContent>
    </Card>
  );
}

/** A search box with a Search button, used above the users, videos and Quick reads tables. */
export function SearchForm({ label, placeholder, value, onChange, onSubmit, className }: {
  label: string;
  placeholder: string;
  value: string;
  onChange: (value: string) => void;
  onSubmit: (e: FormEvent) => void;
  className?: string;
}) {
  return (
    <form className={cn('admin-search flex min-w-0 flex-1 gap-2', className)} onSubmit={onSubmit} role="search">
      <div className="relative flex-1">
        <Search aria-hidden="true" className="pointer-events-none absolute top-1/2 left-3 size-4 -translate-y-1/2 text-muted-foreground" />
        <Input
          aria-label={label}
          placeholder={placeholder}
          className="pl-9"
          value={value}
          maxLength={MAX_ADMIN_SEARCH}
          onChange={(e) => onChange(e.target.value)}
        />
      </div>
      <Button type="submit" variant="secondary">
        Search
      </Button>
    </form>
  );
}

// A date with the IP address it came from underneath. Either can be missing for accounts created
// before IPs were recorded.
export function DateAndIp({ date, ip }: { date: string | null; ip: string | null }) {
  return (
    <div className="flex flex-col gap-0.5 whitespace-nowrap">
      <span className="text-muted-foreground">{date ? formatDate(date) : 'Never'}</span>
      <span className="font-mono text-xs text-muted-foreground">{ip ?? 'Unknown IP'}</span>
    </div>
  );
}

/** Shown instead of the admin tools while the admin's two-step verification is off. */
export function TwoStepRequired({ onShowAccount }: { onShowAccount?: () => void }) {
  return (
    <AdminSection
      id="admin-two-step"
      title="Turn on two-step verification"
      icon={<KeyRound />}
      description="Admin accounts can see every user's email and ban people, so a password alone isn't enough to protect them. Turn on two-step verification on your Account page, then come back here."
    >
      {onShowAccount && (
        <div>
          <Button onClick={onShowAccount}>Go to Account</Button>
        </div>
      )}
    </AdminSection>
  );
}

/** A full-width row for an empty table ("No users found." or "Loading…"). */
export function EmptyRow({ columns, children }: { columns: number; children: ReactNode }) {
  return (
    <TableRow>
      <TableCell colSpan={columns} className="py-8 text-center text-muted-foreground">
        {children}
      </TableCell>
    </TableRow>
  );
}

// Things every tab gets from the page: whether the first load is done (until then an empty list
// means "Loading…"), whether an action is running, and which row's reason form is open.
export interface TabState {
  loaded: boolean;
  acting: boolean;
  /** Which row's reason form is open, e.g. "user:5" or "video:dQw4w9WgXcQ". */
  pending: string | null;
  onPending: (key: string | null) => void;
}

/** "Loading…" until the first load is done, then the list's own empty text. */
export function emptyText(loaded: boolean, empty: string) {
  return loaded ? empty : 'Loading…';
}

// A row of toggle buttons where one is picked, used for every filter with a few choices and for
// switching views. aria-pressed tells screen readers which one is on.
export function FilterChips<T extends string>({ label, options, value, onChange, counts }: {
  label: string;
  options: [T, string][];
  value: T;
  onChange: (value: T) => void;
  /** A number to show after a choice's label, e.g. how many rows it would show. */
  counts?: Partial<Record<T, number>>;
}) {
  return (
    <div role="group" aria-label={label} className="admin-filter-chips flex flex-wrap gap-1">
      {options.map(([key, text]) => (
        <Button
          key={key}
          size="sm"
          variant={value === key ? 'secondary' : 'ghost'}
          aria-pressed={value === key}
          className={cn('rounded-full', value === key && 'bg-primary-soft text-primary ring-1 ring-primary hover:bg-primary-soft')}
          onClick={() => onChange(key)}
        >
          {text}
          {counts?.[key] !== undefined && <span className="tabular-nums">{counts[key]}</span>}
        </Button>
      ))}
    </div>
  );
}

// The look of a native select, matching Input. Native so long lists (every topic) stay usable
// with the keyboard and on phones.
export const selectClassName =
  'h-10 max-w-full rounded-md border border-input bg-card px-3 text-sm shadow-xs outline-none transition-colors focus-visible:border-ring focus-visible:ring-2 focus-visible:ring-ring/40 disabled:opacity-50';

/**
 * A text box that filters a list already on the page as you type, with no Search button. Inside a
 * role="search" landmark so it's easy to find.
 */
export function FilterInput({ label, placeholder, value, onChange }: {
  label: string;
  placeholder: string;
  value: string;
  onChange: (value: string) => void;
}) {
  return (
    <div role="search" className="relative min-w-48 flex-1">
      <Search aria-hidden="true" className="pointer-events-none absolute top-1/2 left-3 size-4 -translate-y-1/2 text-muted-foreground" />
      <Input
        type="search"
        aria-label={label}
        placeholder={placeholder}
        className="pl-9"
        value={value}
        maxLength={MAX_ADMIN_SEARCH}
        onChange={(e) => onChange(e.target.value)}
      />
    </div>
  );
}

/** The row of search box and filters above a list. Wraps on small screens. */
export function Toolbar({ children }: { children: ReactNode }) {
  return <div className="admin-toolbar flex flex-wrap items-center gap-2">{children}</div>;
}

// How many rows the list shows, e.g. "12 shown" or "3 of 12 shown" after a filter on the page.
// A server search that came back full (50 rows) probably left some out, so it says that instead.
export function ResultCount({ loaded, shown, total, full, order = 'newest' }: {
  loaded: boolean;
  shown: number;
  /** All rows before a filter on the page; leave out when the server did all the filtering. */
  total?: number;
  /** The server sent back ADMIN_SEARCH_LIMIT rows, so there may be more it left out. */
  full?: boolean;
  /** How the server picks which rows to send: the newest ones, or the first by name. */
  order?: 'newest' | 'first';
}) {
  if (!loaded) return null;
  return (
    <p className="admin-result-count text-xs text-muted-foreground" aria-live="polite">
      {full
        ? `Showing the ${order} ${ADMIN_SEARCH_LIMIT}. Narrow the search to see others.`
        : total !== undefined && total !== shown
          ? `${shown} of ${total} shown`
          : `${shown} shown`}
    </p>
  );
}

// A table that scrolls on its own with its header kept in view, so a long list doesn't make the
// whole page long.
export function ScrollTable({ children }: { children: ReactNode }) {
  return (
    <div className="admin-table max-h-[30rem] overflow-y-auto rounded-md border">
      <Table>{children}</Table>
    </div>
  );
}

/** The class for a ScrollTable's TableHeader, so it stays at the top while the rows scroll. */
export const stickyHeader = 'sticky top-0 z-10 bg-card';
