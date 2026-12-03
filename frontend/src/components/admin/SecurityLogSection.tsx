import { useState } from 'react';
import { RefreshCw, ShieldAlert } from 'lucide-react';
import type { SecurityEvent } from '../../api/admin';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table';
import { AdminSection, EmptyRow, FilterInput, ResultCount, ScrollTable, selectClassName, stickyHeader, Toolbar } from './AdminParts';
import { SECURITY_EVENT_LABELS } from './adminLabels';

interface Props {
  events: SecurityEvent[];
  /** False until the page's first load is done, so an empty table says "Loading…". */
  loaded: boolean;
  /** Kept by the page, so the "failed events" tile can open the log showing only failures. */
  failuresOnly: boolean;
  onFailuresOnlyChange: (value: boolean) => void;
  refreshing: boolean;
  onRefresh: () => void;
}

/** The event's friendly name, or its name as the log writes it when there's no friendlier one. */
function eventLabel(event: string) {
  return SECURITY_EVENT_LABELS[event] ?? event;
}

/**
 * The admin page's security log table. Filters (event kind, failures only, and text in the user,
 * IP or details) all work on the events already loaded; Refresh loads the newest again.
 */
export default function SecurityLogSection({ events, loaded, failuresOnly, onFailuresOnlyChange, refreshing, onRefresh }: Props) {
  const [eventType, setEventType] = useState('all');
  const [text, setText] = useState('');

  // Only kinds that are in the loaded log are offered, so no choice can show an empty table for
  // that reason alone. A picked kind stays in the list after a refresh drops it.
  const kinds = [...new Set([...events.map((e) => e.event), ...(eventType === 'all' ? [] : [eventType])])]
    .sort((a, b) => eventLabel(a).localeCompare(eventLabel(b)));
  const needle = text.trim().toLowerCase();
  const shownEvents = events.filter(
    (e) =>
      (!failuresOnly || e.outcome === 'failure') &&
      (eventType === 'all' || e.event === eventType) &&
      (needle === '' || [e.user, e.ip, e.detail].some((field) => field.toLowerCase().includes(needle))),
  );
  const filtered = eventType !== 'all' || needle !== '';
  const empty = filtered ? 'No events match these filters.' : failuresOnly ? 'No failures logged.' : 'Nothing logged yet.';

  return (
    <AdminSection
      id="admin-security-log"
      title="Security log"
      description="The latest 100 security events from the server's log file: sign ups, logins, failed logins, blocked requests and admin actions. User is the account id."
      icon={<ShieldAlert />}
    >
      <Toolbar>
        <FilterInput label="Filter security log" placeholder="User id, IP or details" value={text} onChange={setText} />
        <select aria-label="Filter security log by event" className={selectClassName} value={eventType} onChange={(e) => setEventType(e.target.value)}>
          <option value="all">All events</option>
          {kinds.map((kind) => (
            <option key={kind} value={kind}>{eventLabel(kind)}</option>
          ))}
        </select>
        <label className="flex items-center gap-2 text-sm">
          <input
            type="checkbox"
            className="size-4 accent-primary"
            checked={failuresOnly}
            onChange={(e) => onFailuresOnlyChange(e.target.checked)}
          />
          Failures only
        </label>
        <Button variant="outline" size="sm" className="ml-auto" disabled={refreshing} onClick={onRefresh}>
          <RefreshCw aria-hidden="true" className={refreshing ? 'animate-spin' : undefined} />
          {refreshing ? 'Refreshing…' : 'Refresh'}
        </Button>
      </Toolbar>
      <ResultCount loaded={loaded} shown={shownEvents.length} total={events.length} />
      <ScrollTable>
        <TableHeader className={stickyHeader}>
          <TableRow>
            <TableHead scope="col">Time</TableHead>
            <TableHead scope="col">Event</TableHead>
            <TableHead scope="col">Result</TableHead>
            <TableHead scope="col">User</TableHead>
            <TableHead scope="col">IP</TableHead>
            <TableHead scope="col">Details</TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          {shownEvents.length === 0 && <EmptyRow columns={6}>{loaded ? empty : 'Loading…'}</EmptyRow>}
          {/* Everything here comes from the log file and partly from users (e.g. reasons): text only. */}
          {shownEvents.map((event, index) => (
            <TableRow key={`${event.time}-${index}`}>
              <TableCell className="whitespace-nowrap text-muted-foreground">{new Date(event.time).toLocaleString()}</TableCell>
              <TableCell>{eventLabel(event.event)}</TableCell>
              <TableCell>
                <Badge variant={event.outcome === 'failure' ? 'destructive' : 'secondary'}>
                  {event.outcome === 'failure' ? 'Failed' : 'OK'}
                </Badge>
              </TableCell>
              <TableCell className="font-mono text-xs">{event.user}</TableCell>
              <TableCell className="font-mono text-xs text-muted-foreground">{event.ip}</TableCell>
              <TableCell className="text-muted-foreground">{event.detail === '-' ? '' : event.detail}</TableCell>
            </TableRow>
          ))}
        </TableBody>
      </ScrollTable>
    </AdminSection>
  );
}
