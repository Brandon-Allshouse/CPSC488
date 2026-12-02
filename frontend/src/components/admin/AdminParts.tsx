// Small building blocks shared by the admin page's sections.
import { type FormEvent, type ReactNode, useState } from 'react';
import { KeyRound, Search } from 'lucide-react';
import { MAX_ADMIN_REASON, MAX_ADMIN_SEARCH } from '../../validation';
import { Button } from '@/components/ui/button';
import { Card, CardContent, CardDescription, CardHeader } from '@/components/ui/card';
import { Input } from '@/components/ui/input';
import { TableCell, TableRow } from '@/components/ui/table';
import { formatDate } from './adminLabels';

// What each reason form says: the words for its label and its confirm button.
const VERBS = {
  ban: ['banning', 'Confirm ban'],
  remove: ['removing', 'Confirm removal'],
  rewrite: ['rewriting the quiz for', 'Confirm rewrite'],
  dismiss: ['dismissing the reports on', 'Confirm dismiss'],
  hide: ['hiding the Quick read for', 'Confirm hide'],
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
export function SearchForm({ label, placeholder, value, onChange, onSubmit }: {
  label: string;
  placeholder: string;
  value: string;
  onChange: (value: string) => void;
  onSubmit: (e: FormEvent) => void;
}) {
  return (
    <form className="admin-search flex gap-2" onSubmit={onSubmit} role="search">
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
      <span className="font-mono text-xs text-muted-foreground/80">{ip ?? 'Unknown IP'}</span>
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
