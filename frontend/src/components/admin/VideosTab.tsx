import { type FormEvent, useEffect, useState } from 'react';
import { Ban, Film } from 'lucide-react';
import { ADMIN_SEARCH_LIMIT, type AdminVideo, type BannedVideo } from '../../api/admin';
import { fetchTopics, type Topic } from '../../api/feed';
import { MAX_ADMIN_REASON } from '../../validation';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table';
import {
  AdminSection,
  BanReasonForm,
  EmptyRow,
  emptyText,
  FilterChips,
  FilterInput,
  ResultCount,
  ScrollTable,
  SearchForm,
  selectClassName,
  stickyHeader,
  Toolbar,
  type TabState,
} from './AdminParts';
import { formatDate } from './adminLabels';

interface Props extends TabState {
  videos: AdminVideo[];
  bannedVideos: BannedVideo[];
  search: string;
  onSearchChange: (value: string) => void;
  onSearch: (e: FormEvent) => void;
  /** The topic the feed list is narrowed to, or null for every topic. */
  topicId: number | null;
  onTopicChange: (topicId: number | null) => void;
  link: string;
  onLinkChange: (value: string) => void;
  linkReason: string;
  onLinkReasonChange: (value: string) => void;
  onBanLink: (e: FormEvent) => void;
  onBan: (video: AdminVideo, reason: string) => Promise<void>;
  onUnban: (video: BannedVideo) => Promise<void>;
}

type View = 'feed' | 'banned';

// Subjects in name order, each followed by its topics, so the select reads like the topic picker.
// Topics are indented with spaces since a native option can't be styled.
function topicOptions(topics: Topic[]) {
  const byName = (a: Topic, b: Topic) => a.name.localeCompare(b.name);
  const subjects = topics.filter((t) => t.parentId === null).sort(byName);
  return subjects.flatMap((subject) => [
    { id: subject.id, label: subject.name },
    ...topics
      .filter((t) => t.parentId === subject.id)
      .sort(byName)
      .map((t) => ({ id: t.id, label: `   ${t.name}` })),
  ]);
}

/**
 * The Videos tab: ban any video by link at the top, then either the feed's videos (search and
 * topic filter run on the server) or the banned ones (filtered here, they're all loaded).
 */
export default function VideosTab({
  videos, bannedVideos, search, onSearchChange, onSearch, topicId, onTopicChange,
  link, onLinkChange, linkReason, onLinkReasonChange, onBanLink, onBan, onUnban,
  loaded, acting, pending, onPending,
}: Props) {
  const [view, setView] = useState<View>('feed');
  const [topics, setTopics] = useState<Topic[]>([]);
  const [topicsFailed, setTopicsFailed] = useState(false);
  const [bannedFilter, setBannedFilter] = useState('');

  // The public topic list fills the topic filter. If it can't load, the filter just stays at
  // "All topics": the rest of the tab still works.
  useEffect(() => {
    let cancelled = false;
    fetchTopics().then(
      (found) => { if (!cancelled) setTopics(found); },
      () => { if (!cancelled) setTopicsFailed(true); },
    );
    return () => { cancelled = true; };
  }, []);

  const needle = bannedFilter.trim().toLowerCase();
  const shownBanned = needle === ''
    ? bannedVideos
    : bannedVideos.filter((video) =>
        [video.title, video.youtubeId, video.reason, video.bannedBy].some((field) => field?.toLowerCase().includes(needle)));

  return (
    <AdminSection
      id="admin-videos"
      title="Videos"
      icon={<Film />}
      description="Banned videos leave the feed and everyone's liked lists, and are never fetched again. An unbanned video comes back the next time its topic is refreshed."
    >
      <form className="admin-search flex flex-col gap-2 rounded-lg border border-dashed p-3 sm:flex-row" onSubmit={onBanLink}>
        <Input
          aria-label="YouTube link or video id"
          placeholder="YouTube link or video id"
          className="sm:flex-[2]"
          value={link}
          onChange={(e) => onLinkChange(e.target.value)}
        />
        <Input
          aria-label="Reason for banning this link"
          placeholder="Reason"
          className="sm:flex-1"
          value={linkReason}
          maxLength={MAX_ADMIN_REASON}
          onChange={(e) => onLinkReasonChange(e.target.value)}
        />
        <Button type="submit" variant="destructive" className="h-10" disabled={acting || link.trim() === '' || linkReason.trim() === ''}>
          <Ban aria-hidden="true" />
          Ban video
        </Button>
      </form>
      <p className="admin-hint -mt-2 text-xs text-muted-foreground">Works for any YouTube video, even ones not in the feed yet.</p>

      <FilterChips
        label="Which videos"
        options={[['feed', 'In the feed'], ['banned', `Banned (${bannedVideos.length})`]]}
        value={view}
        onChange={setView}
      />

      {view === 'feed' ? (
        <>
          <Toolbar>
            <SearchForm
              label="Search videos"
              placeholder="Title, channel or id"
              value={search}
              onChange={onSearchChange}
              onSubmit={onSearch}
              className="basis-72"
            />
            <select
              aria-label="Filter videos by topic"
              className={selectClassName}
              value={topicId ?? ''}
              disabled={topicsFailed && topics.length === 0}
              onChange={(e) => onTopicChange(e.target.value === '' ? null : Number(e.target.value))}
            >
              <option value="">All topics</option>
              {topicOptions(topics).map((option) => (
                <option key={option.id} value={option.id}>{option.label}</option>
              ))}
            </select>
          </Toolbar>
          <ResultCount loaded={loaded} shown={videos.length} full={videos.length === ADMIN_SEARCH_LIMIT} />
          <ScrollTable>
            <TableHeader className={stickyHeader}>
              <TableRow>
                <TableHead scope="col">Title</TableHead>
                <TableHead scope="col">Channel</TableHead>
                <TableHead scope="col">Topic</TableHead>
                <TableHead scope="col" className="text-right">Action</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {videos.length === 0 && <EmptyRow columns={4}>{emptyText(loaded, 'No videos found.')}</EmptyRow>}
              {videos.map((video) => (
                <TableRow key={video.youtubeId}>
                  <TableCell className="max-w-80 truncate font-medium" title={video.title}>
                    {video.title}
                  </TableCell>
                  <TableCell className="text-muted-foreground">{video.channelTitle}</TableCell>
                  <TableCell>
                    <Badge variant="outline">{video.topic}</Badge>
                  </TableCell>
                  <TableCell className="text-right">
                    {pending === `video:${video.youtubeId}` ? (
                      <BanReasonForm label={video.title} onCancel={() => onPending(null)} onConfirm={(reason) => onBan(video, reason)} />
                    ) : (
                      <Button
                        size="sm"
                        variant="destructive-outline"
                        aria-label={`Ban ${video.title}`}
                        onClick={() => onPending(`video:${video.youtubeId}`)}
                      >
                        Ban
                      </Button>
                    )}
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </ScrollTable>
        </>
      ) : (
        <>
          <Toolbar>
            <FilterInput
              label="Filter banned videos"
              placeholder="Title, id, reason or who banned it"
              value={bannedFilter}
              onChange={setBannedFilter}
            />
          </Toolbar>
          <ResultCount loaded={loaded} shown={shownBanned.length} total={bannedVideos.length} />
          <ScrollTable>
            <TableHeader className={stickyHeader}>
              <TableRow>
                <TableHead scope="col">Video</TableHead>
                <TableHead scope="col">Reason</TableHead>
                <TableHead scope="col">Banned by</TableHead>
                <TableHead scope="col">Date</TableHead>
                <TableHead scope="col" className="text-right">Action</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {shownBanned.length === 0 && (
                <EmptyRow columns={5}>{emptyText(loaded, needle ? 'No banned videos match.' : 'No banned videos.')}</EmptyRow>
              )}
              {shownBanned.map((video) => (
                <TableRow key={video.youtubeId}>
                  <TableCell className="max-w-72 truncate font-medium">{video.title ?? video.youtubeId}</TableCell>
                  <TableCell>{video.reason}</TableCell>
                  <TableCell className="text-muted-foreground">{video.bannedBy ?? 'Deleted account'}</TableCell>
                  <TableCell className="text-muted-foreground">{formatDate(video.bannedAt)}</TableCell>
                  <TableCell className="text-right">
                    <Button
                      size="sm"
                      variant="outline"
                      aria-label={`Unban ${video.title ?? video.youtubeId}`}
                      disabled={acting}
                      onClick={() => onUnban(video)}
                    >
                      Unban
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
