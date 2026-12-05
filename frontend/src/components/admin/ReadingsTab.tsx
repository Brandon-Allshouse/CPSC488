import type { FormEvent } from 'react';
import { BookOpen } from 'lucide-react';
import { ADMIN_SEARCH_LIMIT, type AdminReading, type ReadingSourceFilter, type ReadingStatusFilter } from '../../api/admin';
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
import { formatDate, READING_SOURCE_FILTERS, READING_STATUS_FILTERS } from './adminLabels';

interface Props extends TabState {
  readings: AdminReading[];
  search: string;
  onSearchChange: (value: string) => void;
  onSearch: (e: FormEvent) => void;
  status: ReadingStatusFilter;
  onStatusChange: (status: ReadingStatusFilter) => void;
  source: ReadingSourceFilter;
  onSourceChange: (source: ReadingSourceFilter) => void;
  onRefresh: (reading: AdminReading) => Promise<void>;
  onHide: (reading: AdminReading, reason: string) => Promise<void>;
  onUnhide: (reading: AdminReading) => Promise<void>;
}

/** The row's key and its pending-action key: one per topic and source. */
export function readingRowKey(reading: AdminReading) {
  return `reading:${reading.topicId}:${reading.source}`;
}

/**
 * The Quick reads tab: one row per topic and source (Wikipedia, Wikibooks, Wikiversity, arXiv),
 * searched by topic name and filtered by state and source on the server. Refresh, Hide (with a
 * reason) and Unhide act on that one row's reading.
 */
export default function ReadingsTab({
  readings, search, onSearchChange, onSearch, status, onStatusChange, source, onSourceChange, onRefresh, onHide, onUnhide,
  loaded, acting, pending, onPending,
}: Props) {
  return (
    <AdminSection
      id="admin-readings"
      title="Quick reads"
      icon={<BookOpen />}
      description="Openings from Wikipedia, Wikibooks and Wikiversity and arXiv abstracts shown in the feed, one row per topic and source. Refresh has it looked up again within about 10 minutes. Hide stops showing that one, even after refreshes, until you unhide it. The &quot;Nothing found yet&quot; filter also lists topics a source never looked up."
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
        <FilterChips label="Quick read source" options={READING_SOURCE_FILTERS} value={source} onChange={onSourceChange} />
      </Toolbar>
      <ResultCount loaded={loaded} shown={readings.length} full={readings.length === ADMIN_SEARCH_LIMIT} order="first" />
      <ScrollTable>
        <TableHeader className={stickyHeader}>
          <TableRow>
            <TableHead scope="col">Topic</TableHead>
            <TableHead scope="col">Source</TableHead>
            <TableHead scope="col">Read</TableHead>
            <TableHead scope="col">Updated</TableHead>
            <TableHead scope="col">Status</TableHead>
            <TableHead scope="col" className="text-right">Action</TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          {readings.length === 0 && <EmptyRow columns={6}>{emptyText(loaded, 'No Quick reads found.')}</EmptyRow>}
          {/* Text from wikis and papers: plain text only. The link is built by the backend from a checked id. */}
          {readings.map((reading) => {
            const label = `${reading.topic} from ${reading.sourceName}`;
            return (
              <TableRow key={readingRowKey(reading)}>
                <TableCell>
                  <div className="font-medium">{reading.topic}</div>
                  {reading.subject && <div className="text-xs text-muted-foreground">{reading.subject}</div>}
                </TableCell>
                <TableCell className="whitespace-nowrap">{reading.sourceName}</TableCell>
                <TableCell className="max-w-96">
                  {reading.title && reading.url ? (
                    <a href={reading.url} target="_blank" rel="noopener noreferrer" className="font-medium underline-offset-2 hover:underline">
                      {reading.title}
                    </a>
                  ) : (
                    <span className="text-muted-foreground">{reading.fetchedAt ? 'Nothing fits' : 'Not looked up yet'}</span>
                  )}
                  {reading.extract && <p className="line-clamp-2 text-xs text-muted-foreground">{reading.extract}</p>}
                </TableCell>
                <TableCell className="whitespace-nowrap text-muted-foreground">
                  {reading.fetchedAt ? formatDate(reading.fetchedAt) : 'Never'}
                </TableCell>
                <TableCell>
                  <div className="flex flex-wrap gap-1">
                    {reading.topicHidden ? (
                      <Badge variant="destructive">Hidden (whole topic)</Badge>
                    ) : reading.hidden ? (
                      <Badge variant="destructive">Hidden</Badge>
                    ) : (
                      <Badge variant="success">Shown</Badge>
                    )}
                    {reading.refreshRequested && <Badge variant="secondary">Refresh asked</Badge>}
                  </div>
                </TableCell>
                <TableCell className="text-right">
                  {pending === readingRowKey(reading) ? (
                    <BanReasonForm verb="hide" label={label} onCancel={() => onPending(null)} onConfirm={(reason) => onHide(reading, reason)} />
                  ) : (
                    <div className="flex justify-end gap-2">
                      <Button
                        size="sm"
                        variant="outline"
                        aria-label={`Refresh the Quick read for ${label}`}
                        disabled={acting || reading.fetchedAt === null || reading.refreshRequested}
                        onClick={() => onRefresh(reading)}
                      >
                        Refresh
                      </Button>
                      {reading.hidden ? (
                        <Button
                          size="sm"
                          variant="outline"
                          aria-label={reading.topicHidden ? `Unhide every Quick read for ${reading.topic}` : `Unhide the Quick read for ${label}`}
                          disabled={acting}
                          onClick={() => onUnhide(reading)}
                        >
                          {reading.topicHidden ? 'Unhide all' : 'Unhide'}
                        </Button>
                      ) : (
                        <Button
                          size="sm"
                          variant="destructive-outline"
                          aria-label={`Hide the Quick read for ${label}`}
                          // only a stored reading can be hidden on its own
                          disabled={reading.readingId === null}
                          onClick={() => onPending(readingRowKey(reading))}
                        >
                          Hide
                        </Button>
                      )}
                    </div>
                  )}
                </TableCell>
              </TableRow>
            );
          })}
        </TableBody>
      </ScrollTable>
    </AdminSection>
  );
}
