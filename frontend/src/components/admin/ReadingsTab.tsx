import { useState, type FormEvent } from 'react';
import { BookOpen } from 'lucide-react';
import {
  ADMIN_SEARCH_LIMIT,
  type AdminReading,
  type BlockedPicture,
  type ReadingSourceFilter,
  type ReadingStatusFilter,
} from '../../api/admin';
import CommonsPicture from '../CommonsPicture';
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
  /** The Commons files admins hid, newest first. */
  blockedPictures: BlockedPicture[];
  onHidePicture: (reading: AdminReading, reason: string) => Promise<void>;
  onAllowPicture: (picture: BlockedPicture) => Promise<void>;
}

type View = 'readings' | 'pictures';

/** The row's key and its pending-action key: one per topic and source. */
export function readingRowKey(reading: AdminReading) {
  return `reading:${reading.topicId}:${reading.source}`;
}

/** The pending-action key of a reading's "Hide picture" reason form. */
export function pictureRowKey(reading: AdminReading) {
  return `picture:${reading.topicId}:${reading.source}`;
}

/**
 * The Quick reads tab: one row per topic and source (Wikipedia, Wikibooks, Wikiversity, arXiv),
 * searched by topic name and filtered by state and source on the server. Refresh, Hide (with a
 * reason) and Unhide act on that one row's reading. A wiki reading's Commons picture shows with
 * its credit, so "Hide picture" (with a reason) hides exactly what the admin sees; the hidden
 * pictures are listed under their own filter, with "Allow picture again".
 */
export default function ReadingsTab({
  readings, search, onSearchChange, onSearch, status, onStatusChange, source, onSourceChange, onRefresh, onHide, onUnhide,
  blockedPictures, onHidePicture, onAllowPicture,
  loaded, acting, pending, onPending,
}: Props) {
  const [view, setView] = useState<View>('readings');
  return (
    <AdminSection
      id="admin-readings"
      title="Quick reads"
      icon={<BookOpen />}
      description="Openings from Wikipedia, Wikibooks and Wikiversity and arXiv abstracts shown in the feed, one row per topic and source. Refresh has it looked up again within about 10 minutes. Hide stops showing that one, even after refreshes, until you unhide it. Hide picture takes a Commons picture off every Quick read that uses that file and keeps refreshes from bringing it back. The &quot;Nothing found yet&quot; filter also lists topics a source never looked up."
    >
      <FilterChips
        label="Which list"
        options={[['readings', 'Quick reads'], ['pictures', `Hidden pictures (${blockedPictures.length})`]]}
        value={view}
        onChange={setView}
      />
      {view === 'readings' ? (
        <>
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
                      {reading.image && (
                        <div className="mt-2 max-w-56">
                          <CommonsPicture image={reading.image} alt={`Picture on ${label}`} size="small" />
                        </div>
                      )}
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
                      ) : pending === pictureRowKey(reading) ? (
                        <BanReasonForm
                          verb="hidePicture"
                          label={label}
                          onCancel={() => onPending(null)}
                          onConfirm={(reason) => onHidePicture(reading, reason)}
                        />
                      ) : (
                        <div className="flex flex-wrap justify-end gap-2">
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
                          {reading.image && (
                            <Button
                              size="sm"
                              variant="destructive-outline"
                              aria-label={`Hide the picture on ${label}`}
                              disabled={acting}
                              onClick={() => onPending(pictureRowKey(reading))}
                            >
                              Hide picture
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
        </>
      ) : (
        <>
          <p className="text-xs text-muted-foreground">
            These Commons files are kept off every Quick read. Allowing one again doesn't put it back right away: a Quick read gets it the next time it's looked up (Refresh does that within about 10 minutes).
          </p>
          <ResultCount loaded={loaded} shown={blockedPictures.length} />
          <ScrollTable>
            <TableHeader className={stickyHeader}>
              <TableRow>
                <TableHead scope="col">File</TableHead>
                <TableHead scope="col">Hidden on</TableHead>
                <TableHead scope="col">Reason</TableHead>
                <TableHead scope="col">Hidden by</TableHead>
                <TableHead scope="col">Date</TableHead>
                <TableHead scope="col" className="text-right">Action</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {blockedPictures.length === 0 && <EmptyRow columns={6}>{emptyText(loaded, 'No hidden pictures.')}</EmptyRow>}
              {/* The file name came from Commons: plain text only. The picture itself isn't loaded here. */}
              {blockedPictures.map((picture) => (
                <TableRow key={picture.id}>
                  <TableCell className="max-w-72 break-words font-medium">
                    {picture.filePage ? (
                      <a href={picture.filePage} target="_blank" rel="noopener noreferrer" className="underline-offset-2 hover:underline">
                        {picture.file}
                        <span className="sr-only"> (opens Wikimedia Commons in a new tab)</span>
                      </a>
                    ) : picture.file}
                  </TableCell>
                  <TableCell className="text-muted-foreground">{picture.hiddenFrom ?? '–'}</TableCell>
                  <TableCell>{picture.reason}</TableCell>
                  <TableCell className="text-muted-foreground">{picture.blockedBy ?? 'Deleted account'}</TableCell>
                  <TableCell className="whitespace-nowrap text-muted-foreground">{formatDate(picture.blockedAt)}</TableCell>
                  <TableCell className="text-right">
                    <Button
                      size="sm"
                      variant="outline"
                      aria-label={`Allow ${picture.file} again`}
                      disabled={acting}
                      onClick={() => onAllowPicture(picture)}
                    >
                      Allow picture again
                    </Button>
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </ScrollTable>
        </>
      )}
    </AdminSection>
  );
}
