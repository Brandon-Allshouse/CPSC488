import type { FormEvent } from 'react';
import { Users } from 'lucide-react';
import { ADMIN_SEARCH_LIMIT, type AdminUser, type UserStatusFilter } from '../../api/admin';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table';
import {
  AdminSection,
  BanReasonForm,
  DateAndIp,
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
import { USER_STATUS_FILTERS } from './adminLabels';

interface Props extends TabState {
  users: AdminUser[];
  /** The admin looking at the page, who can't ban themselves. */
  selfId: number;
  search: string;
  onSearchChange: (value: string) => void;
  onSearch: (e: FormEvent) => void;
  status: UserStatusFilter;
  onStatusChange: (status: UserStatusFilter) => void;
  onBan: (row: AdminUser, reason: string) => Promise<void>;
  onUnban: (row: AdminUser) => Promise<void>;
}

/**
 * The Users tab: search by name, email or IP, filter by status (done on the server, so it isn't
 * only the first 50), and ban or unban. Admins, yourself included, can't be banned from here.
 */
export default function UsersTab({
  users, selfId, search, onSearchChange, onSearch, status, onStatusChange, onBan, onUnban, loaded, acting, pending, onPending,
}: Props) {
  return (
    <AdminSection
      id="admin-users"
      title="Users"
      icon={<Users />}
      description="Banning logs the user out everywhere and blocks their login. Search by IP to find other accounts from the same place."
    >
      <Toolbar>
        <SearchForm
          label="Search users"
          placeholder="Username, email or IP address"
          value={search}
          onChange={onSearchChange}
          onSubmit={onSearch}
          className="basis-72"
        />
        <FilterChips label="Show users" options={USER_STATUS_FILTERS} value={status} onChange={onStatusChange} />
      </Toolbar>
      <ResultCount loaded={loaded} shown={users.length} full={users.length === ADMIN_SEARCH_LIMIT} />
      <ScrollTable>
        <TableHeader className={stickyHeader}>
          <TableRow>
            <TableHead scope="col">Username</TableHead>
            <TableHead scope="col">Email</TableHead>
            <TableHead scope="col">Joined</TableHead>
            <TableHead scope="col">Last login</TableHead>
            <TableHead scope="col">Status</TableHead>
            <TableHead scope="col" className="text-right">Action</TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          {users.length === 0 && <EmptyRow columns={6}>{emptyText(loaded, 'No users found.')}</EmptyRow>}
          {users.map((row) => (
            <TableRow key={row.id}>
              <TableCell className="font-medium">{row.username}</TableCell>
              <TableCell className="text-muted-foreground">{row.email}</TableCell>
              <TableCell>
                <DateAndIp date={row.createdAt} ip={row.signupIp} />
              </TableCell>
              <TableCell>
                <DateAndIp date={row.lastLoginAt} ip={row.lastLoginIp} />
              </TableCell>
              <TableCell>
                {row.admin ? (
                  <Badge>Admin</Badge>
                ) : row.bannedAt ? (
                  <Badge variant="destructive">{`Banned: ${row.banReason}`}</Badge>
                ) : (
                  <Badge variant="success">Active</Badge>
                )}
              </TableCell>
              <TableCell className="text-right">
                {row.admin || row.id === selfId ? null : row.bannedAt ? (
                  <Button size="sm" variant="outline" aria-label={`Unban ${row.username}`} disabled={acting} onClick={() => onUnban(row)}>
                    Unban
                  </Button>
                ) : pending === `user:${row.id}` ? (
                  <BanReasonForm label={row.username} onCancel={() => onPending(null)} onConfirm={(reason) => onBan(row, reason)} />
                ) : (
                  <Button size="sm" variant="destructive-outline" aria-label={`Ban ${row.username}`} onClick={() => onPending(`user:${row.id}`)}>
                    Ban
                  </Button>
                )}
              </TableCell>
            </TableRow>
          ))}
        </TableBody>
      </ScrollTable>
    </AdminSection>
  );
}
