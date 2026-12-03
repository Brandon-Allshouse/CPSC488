import { useState } from 'react';
import { Sparkles } from 'lucide-react';
import type { AiTopic } from '../../api/admin';
import { Button } from '@/components/ui/button';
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
  stickyHeader,
  Toolbar,
  type TabState,
} from './AdminParts';
import { formatDate, needsReview, TOPIC_STATUS_FILTERS, TOPIC_STATUS_LABELS, type TopicStatusFilter } from './adminLabels';

interface Props extends TabState {
  topics: AiTopic[];
  /** Kept by the page, so the "needs attention" tile can open this tab already filtered. */
  status: TopicStatusFilter;
  onStatusChange: (status: TopicStatusFilter) => void;
  onApprove: (topic: AiTopic) => Promise<void>;
  onRemove: (topic: AiTopic, reason: string) => Promise<void>;
}

// Whether a topic belongs under a status filter. "Needs review" is waiting and held together.
function matchesStatus(topic: AiTopic, status: TopicStatusFilter) {
  if (status === 'all') return true;
  if (status === 'review') return needsReview(topic);
  return topic.status === status;
}

/**
 * The Topics tab: topics users added with the AI topic finder, filtered here by review status and
 * name (the server sends them all). Approve shows a hidden one to everyone; Remove asks why.
 */
export default function TopicsTab({ topics, status, onStatusChange, onApprove, onRemove, loaded, acting, pending, onPending }: Props) {
  const [nameFilter, setNameFilter] = useState('');
  const needle = nameFilter.trim().toLowerCase();
  const shown = topics.filter((topic) => matchesStatus(topic, status) && topic.name.toLowerCase().includes(needle));
  const counts = Object.fromEntries(
    TOPIC_STATUS_FILTERS.map(([key]) => [key, topics.filter((topic) => matchesStatus(topic, key)).length]),
  ) as Record<TopicStatusFilter, number>;

  return (
    <AdminSection
      id="admin-ai-topics"
      title="AI-added topics"
      icon={<Sparkles />}
      description="Topics users added with the AI topic finder. Only the people who follow a new topic see it until the AI review passes it. Ones the review couldn't clear are held here, first in the list, until you approve or remove them. Removing one also removes its videos and blocks the name, so it can't be added again."
    >
      <Toolbar>
        <FilterInput label="Filter topics by name" placeholder="Topic name" value={nameFilter} onChange={setNameFilter} />
        <FilterChips label="Show topics" options={TOPIC_STATUS_FILTERS} value={status} onChange={onStatusChange} counts={loaded ? counts : undefined} />
      </Toolbar>
      <ResultCount loaded={loaded} shown={shown.length} total={topics.length} />
      <ScrollTable>
        <TableHeader className={stickyHeader}>
          <TableRow>
            <TableHead scope="col">Topic</TableHead>
            <TableHead scope="col">Subject</TableHead>
            <TableHead scope="col">Added by</TableHead>
            <TableHead scope="col">Date</TableHead>
            <TableHead scope="col">Picked by</TableHead>
            <TableHead scope="col">Seen by</TableHead>
            <TableHead scope="col" className="text-right">Action</TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          {shown.length === 0 && (
            <EmptyRow columns={7}>
              {emptyText(loaded, topics.length === 0 ? 'No AI-added topics yet.' : 'No topics match these filters.')}
            </EmptyRow>
          )}
          {shown.map((topic) => (
            <TableRow key={topic.id}>
              <TableCell className="font-medium">{topic.name}</TableCell>
              <TableCell className="text-muted-foreground">{topic.subject ?? 'New subject'}</TableCell>
              <TableCell className="text-muted-foreground">{topic.addedBy ?? 'Deleted account'}</TableCell>
              <TableCell className="text-muted-foreground">{formatDate(topic.createdAt)}</TableCell>
              <TableCell className="tabular-nums">{topic.picks}</TableCell>
              <TableCell className="text-muted-foreground">{TOPIC_STATUS_LABELS[topic.status]}</TableCell>
              <TableCell className="text-right">
                {pending === `topic:${topic.id}` ? (
                  <BanReasonForm verb="remove" label={topic.name} onCancel={() => onPending(null)} onConfirm={(reason) => onRemove(topic, reason)} />
                ) : (
                  <div className="flex justify-end gap-2">
                    {needsReview(topic) && (
                      <Button size="sm" variant="outline" aria-label={`Approve ${topic.name}`} disabled={acting} onClick={() => onApprove(topic)}>
                        Approve
                      </Button>
                    )}
                    <Button size="sm" variant="destructive-outline" aria-label={`Remove ${topic.name}`} onClick={() => onPending(`topic:${topic.id}`)}>
                      Remove
                    </Button>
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
