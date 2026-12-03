import type { FormEvent } from 'react';
import { Download, History } from 'lucide-react';
import { ADMIN_SEARCH_LIMIT, type AdminAction, type AdminActionType, type SecurityEvent } from '../../api/admin';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table';
import {
  AdminSection,
  EmptyRow,
  emptyText,
  FilterChips,
  ResultCount,
  ScrollTable,
  SearchForm,
  selectClassName,
  stickyHeader,
  Toolbar,
} from './AdminParts';
import { ACTION_LABELS, formatDate, MILD_ACTIONS } from './adminLabels';
import SecurityLogSection from './SecurityLogSection';

export type ActivityView = 'actions' | 'security';

interface Props {
  loaded: boolean;
  view: ActivityView;
  onViewChange: (view: ActivityView) => void;
  actions: AdminAction[];
  actionType: AdminActionType | 'all';
  onActionTypeChange: (type: AdminActionType | 'all') => void;
  actionSearch: string;
  onActionSearchChange: (value: string) => void;
  onActionSearch: (e: FormEvent) => void;
  downloading: boolean;
  onDownload: () => void;
  events: SecurityEvent[];
  failuresOnly: boolean;
  onFailuresOnlyChange: (value: boolean) => void;
  refreshingLog: boolean;
  onRefreshLog: () => void;
}

const ACTION_TYPES = Object.entries(ACTION_LABELS) as [AdminActionType, string][];

/**
 * The Activity tab: what admins did (filtered by kind and text on the server, with the full CSV
 * download) or the server's security log, one at a time.
 */
export default function ActivityTab(props: Props) {
  const { loaded, view, onViewChange, actions, actionType, onActionTypeChange, actionSearch, onActionSearchChange, onActionSearch } = props;
  return (
    <>
      <FilterChips
        label="Which activity"
        options={[['actions', 'Admin actions'], ['security', 'Security log']]}
        value={view}
        onChange={onViewChange}
      />
      {view === 'security' ? (
        <SecurityLogSection
          events={props.events}
          loaded={loaded}
          failuresOnly={props.failuresOnly}
          onFailuresOnlyChange={props.onFailuresOnlyChange}
          refreshing={props.refreshingLog}
          onRefresh={props.onRefreshLog}
        />
      ) : (
        <AdminSection
          id="admin-actions"
          title="Recent admin actions"
          icon={<History />}
          description="The 50 newest that match. The CSV download has every action ever taken."
        >
          <Toolbar>
            <SearchForm
              label="Search admin actions"
              placeholder="Admin, target or reason"
              value={actionSearch}
              onChange={onActionSearchChange}
              onSubmit={onActionSearch}
              className="basis-72"
            />
            <select
              aria-label="Filter admin actions by type"
              className={selectClassName}
              value={actionType}
              onChange={(e) => onActionTypeChange(e.target.value as AdminActionType | 'all')}
            >
              <option value="all">All actions</option>
              {ACTION_TYPES.map(([key, label]) => (
                <option key={key} value={key}>{label}</option>
              ))}
            </select>
            <Button variant="outline" className="h-10" onClick={props.onDownload} disabled={props.downloading}>
              <Download aria-hidden="true" />
              {props.downloading ? 'Preparing file...' : 'Download full log (CSV)'}
            </Button>
          </Toolbar>
          <ResultCount loaded={loaded} shown={actions.length} full={actions.length === ADMIN_SEARCH_LIMIT} />
          <ScrollTable>
            <TableHeader className={stickyHeader}>
              <TableRow>
                <TableHead scope="col">Date</TableHead>
                <TableHead scope="col">Admin</TableHead>
                <TableHead scope="col">Action</TableHead>
                <TableHead scope="col">Target</TableHead>
                <TableHead scope="col">IP</TableHead>
                <TableHead scope="col">Reason</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {actions.length === 0 && <EmptyRow columns={6}>{emptyText(loaded, actionType === 'all' && actionSearch.trim() === '' ? 'Nothing yet.' : 'No admin actions match.')}</EmptyRow>}
              {actions.map((entry) => (
                <TableRow key={entry.id}>
                  <TableCell className="text-muted-foreground">{formatDate(entry.createdAt)}</TableCell>
                  <TableCell>{entry.admin ?? 'Deleted account'}</TableCell>
                  <TableCell>
                    <Badge variant={MILD_ACTIONS.includes(entry.action) ? 'secondary' : 'destructive'}>{ACTION_LABELS[entry.action]}</Badge>
                  </TableCell>
                  <TableCell className="font-mono text-xs">{entry.target}</TableCell>
                  <TableCell className="font-mono text-xs text-muted-foreground">{entry.ip ?? 'Unknown'}</TableCell>
                  <TableCell>{entry.reason ?? ''}</TableCell>
                </TableRow>
              ))}
            </TableBody>
          </ScrollTable>
        </AdminSection>
      )}
    </>
  );
}
