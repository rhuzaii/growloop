import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router';
import { Alert, Card, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import { formatDateTime, shortId } from '../../lib/format';
import { useCustomerNames } from '../purchases/hooks';
import { Pager } from '../purchases/shared';
import { unit } from './loyaltyFormat';

/** Customer loyalty accounts of the café (OWNER, MANAGER). */
export function LoyaltyAccountsPage() {
  const [sort, setSort] = useState('lastActivityAt,desc');
  const [page, setPage] = useState(0);
  const accounts = useQuery({ queryKey: ['loyalty-accounts', sort, page], queryFn: () => api.loyaltyAccounts({ sort, page, size: 20 }) });
  const names = useCustomerNames(accounts.data?.items.map((a) => a.customerId) ?? []);
  return (
    <Card title="Loyalty accounts">
      <div className="mb-4">
        <label htmlFor="sort" className="mb-1 block text-sm font-medium">Sort by</label>
        <select id="sort" value={sort} onChange={(e) => { setSort(e.target.value); setPage(0); }} className="rounded-md border border-gray-300 px-3 py-2 text-sm">
          <option value="lastActivityAt,desc">Most recent activity</option>
          <option value="balance,desc">Highest balance</option>
          <option value="balance,asc">Lowest balance</option>
        </select>
      </div>
      {accounts.isPending && <Spinner label="Loading accounts…" />}
      {accounts.isError && <Alert>{errorMessage(accounts.error)}</Alert>}
      {accounts.data && accounts.data.items.length === 0 && <p className="py-6 text-center text-sm text-muted">No loyalty accounts yet. One is opened on a customer's first award.</p>}
      {accounts.data && accounts.data.items.length > 0 && (
        <>
          <ul className="divide-y divide-gray-100" aria-label="Accounts">
            {accounts.data.items.map((a) => (
              <li key={a.customerId} className="flex items-center justify-between py-2 text-sm">
                <Link className="font-medium text-brand-700 underline" to={`/app/customers/${a.customerId}`}>{names.get(a.customerId) ?? `Customer ${shortId(a.customerId)}`}</Link>
                <span>{unit(a.loyaltyType, a.balance)}{a.lastActivityAt && <span className="text-xs text-muted"> · {formatDateTime(a.lastActivityAt)}</span>}</span>
              </li>
            ))}
          </ul>
          <Pager page={accounts.data.page} totalPages={accounts.data.totalPages} totalElements={accounts.data.totalElements} onPage={setPage} />
        </>
      )}
    </Card>
  );
}
