import { useState } from 'react';
import { RefreshCw, ShieldAlert } from 'lucide-react';
import type { SecurityEvent } from '../../api/admin';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table';
import { AdminSection, EmptyRow } from './AdminParts';
import { SECURITY_EVENT_LABELS } from './adminLabels';

interface Props {
  events: SecurityEvent[];
  /** False until the page's first load is done, so an empty table says "Loading…". */
  loaded: boolean;
  refreshing: boolean;
  onRefresh: () => void;
}

/** The admin page's security log table, with a "Failures only" filter and a Refresh button. */
export default function SecurityLogSection({ events, loaded, refreshing, onRefresh }: Props) {
  const [failuresOnly, setFailuresOnly] = useState(false);
  const shownEvents = failuresOnly ? events.filter((e) => e.outcome === 'failure') : events;
  const empty = failuresOnly ? 'No failures logged.' : 'Nothing logged yet.';

  return (
    <AdminSection
      id="admin-security-log"
      title="Security log"
      description="The latest 100 security events from the server's log file: sign ups, logins, failed logins, blocked requests and admin actions. User is the account id."
      icon={<ShieldAlert />}
    >
      <div className="flex flex-wrap items-center gap-3">
        <label className="flex items-center gap-2 text-sm">
          <input
            type="checkbox"
            className="size-4 accent-primary"
            checked={failuresOnly}
            onChange={(e) => setFailuresOnly(e.target.checked)}
          />
          Failures only
        </label>
        <Button variant="outline" size="sm" className="ml-auto" disabled={refreshing} onClick={onRefresh}>
          <RefreshCw aria-hidden="true" className={refreshing ? 'animate-spin' : undefined} />
          {refreshing ? 'Refreshing…' : 'Refresh'}
        </Button>
      </div>
      <div className="max-h-[28rem] overflow-y-auto rounded-md border">
        <Table>
          <TableHeader className="sticky top-0 z-10 bg-card">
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
                <TableCell>{SECURITY_EVENT_LABELS[event.event] ?? event.event}</TableCell>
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
        </Table>
      </div>
    </AdminSection>
  );
}
