import type { FormEvent } from 'react';
import { BookOpen } from 'lucide-react';
import { ADMIN_SEARCH_LIMIT, type AdminReading, type ReadingStatusFilter } from '../../api/admin';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table';
import {
  AdminSection,
  BanReasonForm,
  EmptyRow,
  emptyText,
  FilterChips,
  ResultCount,
  ScrollTable,
  SearchForm,
  stickyHeader,
  Toolbar,
  type TabState,
} from './AdminParts';
import { formatDate, READING_STATUS_FILTERS } from './adminLabels';

interface Props extends TabState {
  readings: AdminReading[];
  search: string;
  onSearchChange: (value: string) => void;
  onSearch: (e: FormEvent) => void;
  status: ReadingStatusFilter;
  onStatusChange: (status: ReadingStatusFilter) => void;
  onRefresh: (reading: AdminReading) => Promise<void>;
  onHide: (reading: AdminReading, reason: string) => Promise<void>;
  onUnhide: (reading: AdminReading) => Promise<void>;
}

/**
 * The Quick reads tab: each topic's Wikipedia opening, searched by topic name and filtered by
 * state on the server. Refresh, Hide (with a reason) and Unhide work as before.
 */
export default function ReadingsTab({
  readings, search, onSearchChange, onSearch, status, onStatusChange, onRefresh, onHide, onUnhide, loaded, acting, pending, onPending,
}: Props) {
  return (
    <AdminSection
      id="admin-readings"
      title="Quick reads"
      icon={<BookOpen />}
      description="Wikipedia openings shown in the feed. Refresh has it looked up again within about 10 minutes. Hide stops showing it, even after refreshes, until you unhide it. The &quot;No article yet&quot; filter also lists topics never looked up."
    >
      <Toolbar>
        <SearchForm
          label="Search Quick reads"
          placeholder="Topic name"
          value={search}
          onChange={onSearchChange}
          onSubmit={onSearch}
          className="basis-72"
        />
        <FilterChips label="Show Quick reads" options={READING_STATUS_FILTERS} value={status} onChange={onStatusChange} />
      </Toolbar>
      <ResultCount loaded={loaded} shown={readings.length} full={readings.length === ADMIN_SEARCH_LIMIT} order="first" />
      <ScrollTable>
        <TableHeader className={stickyHeader}>
          <TableRow>
            <TableHead scope="col">Topic</TableHead>
            <TableHead scope="col">Article</TableHead>
            <TableHead scope="col">Updated</TableHead>
            <TableHead scope="col">Status</TableHead>
            <TableHead scope="col" className="text-right">Action</TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          {readings.length === 0 && <EmptyRow columns={5}>{emptyText(loaded, 'No Quick reads found.')}</EmptyRow>}
          {/* Wikipedia text: plain text only. The link is built by the backend from a page id. */}
          {readings.map((reading) => (
            <TableRow key={reading.topicId}>
              <TableCell>
                <div className="font-medium">{reading.topic}</div>
                {reading.subject && <div className="text-xs text-muted-foreground">{reading.subject}</div>}
              </TableCell>
              <TableCell className="max-w-96">
                {reading.title && reading.url ? (
                  <a href={reading.url} target="_blank" rel="noopener noreferrer" className="font-medium underline-offset-2 hover:underline">
                    {reading.title}
                  </a>
                ) : (
                  <span className="text-muted-foreground">{reading.fetchedAt ? 'No article fits' : 'Not looked up yet'}</span>
                )}
                {reading.extract && <p className="line-clamp-2 text-xs text-muted-foreground">{reading.extract}</p>}
              </TableCell>
              <TableCell className="whitespace-nowrap text-muted-foreground">
                {reading.fetchedAt ? formatDate(reading.fetchedAt) : 'Never'}
              </TableCell>
              <TableCell>
                <div className="flex flex-wrap gap-1">
                  {reading.hidden ? <Badge variant="destructive">Hidden</Badge> : <Badge variant="success">Shown</Badge>}
                  {reading.refreshRequested && <Badge variant="secondary">Refresh asked</Badge>}
                </div>
              </TableCell>
              <TableCell className="text-right">
                {pending === `reading:${reading.topicId}` ? (
                  <BanReasonForm verb="hide" label={reading.topic} onCancel={() => onPending(null)} onConfirm={(reason) => onHide(reading, reason)} />
                ) : (
                  <div className="flex justify-end gap-2">
                    <Button
                      size="sm"
                      variant="outline"
                      aria-label={`Refresh the Quick read for ${reading.topic}`}
                      disabled={acting || reading.fetchedAt === null || reading.refreshRequested}
                      onClick={() => onRefresh(reading)}
                    >
                      Refresh
                    </Button>
                    {reading.hidden ? (
                      <Button
                        size="sm"
                        variant="outline"
                        aria-label={`Unhide the Quick read for ${reading.topic}`}
                        disabled={acting}
                        onClick={() => onUnhide(reading)}
                      >
                        Unhide
                      </Button>
                    ) : (
                      <Button
                        size="sm"
                        variant="destructive-outline"
                        aria-label={`Hide the Quick read for ${reading.topic}`}
                        onClick={() => onPending(`reading:${reading.topicId}`)}
                      >
                        Hide
                      </Button>
                    )}
                  </div>
                )}
              </TableCell>
            </TableRow>
          ))}
        </TableBody>
      </ScrollTable>
    </AdminSection>
  );
}
