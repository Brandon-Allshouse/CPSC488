import type { ReactNode } from 'react';
import { Ban, Film, ShieldCheck, UserX, Users } from 'lucide-react';
import type { AdminStats } from '../../api/admin';
import { cn } from '@/lib/utils';
import { AdminSection } from './AdminParts';

// One "needs attention" tile: what to look at, how many, and the tab that shows them.
export interface AttentionItem {
  label: string;
  /** undefined until the first load is done, shown as a dash rather than a wrong 0. */
  count: number | undefined;
  hint: string;
  icon: ReactNode;
  onOpen: () => void;
}

/**
 * The strip at the top of the admin page: the five site totals, then tiles for work waiting on an
 * admin (topics to review, reported quizzes, failed security events). Those tiles are buttons
 * that open the tab that lists them. Every number comes from data the page already loaded.
 */
export default function AdminOverview({ stats, attention }: { stats: AdminStats | null; attention: AttentionItem[] }) {
  const statTiles: [string, number | undefined, ReactNode][] = [
    ['Users', stats?.users, <Users key="users" />],
    ['Banned users', stats?.bannedUsers, <UserX key="banned-users" />],
    ['Admins', stats?.admins, <ShieldCheck key="admins" />],
    ['Videos', stats?.videos, <Film key="videos" />],
    ['Banned videos', stats?.bannedVideos, <Ban key="banned-videos" />],
  ];

  return (
    <AdminSection id="admin-overview" title="Overview" icon={<ShieldCheck />}>
      <dl className="admin-stats grid grid-cols-2 gap-2 sm:grid-cols-3 lg:grid-cols-5">
        {statTiles.map(([label, value, icon]) => (
          <div key={label} className="rounded-lg border bg-background/50 px-3 py-2">
            <dt className="flex items-center gap-1.5 text-xs text-muted-foreground [&_svg]:size-3.5">
              {icon}
              {label}
            </dt>
            <dd className="text-xl font-semibold tabular-nums">{value ?? '–'}</dd>
          </div>
        ))}
      </dl>
      <div className="flex flex-col gap-2">
        <h3 className="text-sm font-medium text-muted-foreground">Needs attention</h3>
        <ul className="admin-attention grid gap-2 sm:grid-cols-3">
          {attention.map(({ label, count, hint, icon, onOpen }) => (
            <li key={label}>
              <button
                type="button"
                onClick={onOpen}
                className={cn(
                  'flex w-full cursor-pointer items-center gap-3 rounded-lg border px-3 py-2 text-left transition-colors duration-150 outline-none hover:border-primary/50 focus-visible:ring-[3px] focus-visible:ring-ring/50',
                  count ? 'border-primary/40 bg-primary/5' : 'bg-background/50',
                )}
              >
                <span aria-hidden="true" className="text-muted-foreground [&_svg]:size-4">{icon}</span>
                <span className="min-w-0 flex-1">
                  <span className="block text-sm font-medium">{label}</span>
                  <span className="block truncate text-xs text-muted-foreground">{hint}</span>
                </span>
                <span className={cn('text-xl font-semibold tabular-nums', count ? 'text-primary' : 'text-muted-foreground')}>
                  {count ?? '–'}
                </span>
              </button>
            </li>
          ))}
        </ul>
      </div>
    </AdminSection>
  );
}
