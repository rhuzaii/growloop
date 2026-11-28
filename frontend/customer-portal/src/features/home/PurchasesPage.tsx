import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { useSearchParams } from 'react-router';
import { Alert, Card, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage, isApiError } from '../../lib/api/problem';
import { knownCafes } from '../../lib/cafes';
import { formatDateTime, formatMoney } from '../../lib/format';
import { pendingRetry } from './retryPolicy';


/**
 * The customer's own purchase history at one café (read-only: customers never record or cancel purchases).
 * The customer is the token's sub; the café is a selection the server checks against the customer's memberships.
 */
export function PurchasesPage() {
  const [params, setParams] = useSearchParams();
  const profile = useQuery({ queryKey: ['me'], queryFn: api.me, retry: false });
  const [page, setPage] = useState(0);
  const memberships = (profile.data?.memberships ?? []).filter((m) => m.membershipStatus === 'ACTIVE');
  const selected = params.get('cafe') ?? memberships[0]?.businessId ?? null;
  const names = new Map(knownCafes().map((c) => [c.businessId, c.name]));

  const purchases = useQuery({
    queryKey: ['my-purchases', selected, page],
    queryFn: () => api.myPurchases(selected as string, page),
    enabled: !!selected,
    retry: (count, error) => isApiError(error) && error.retryable && count < pendingRetry.attempts,
    retryDelay: () => pendingRetry.delayMs,
  });

  if (profile.isPending) return <Spinner />;
  if (profile.isError) return <Alert>{errorMessage(profile.error)}</Alert>;
  if (memberships.length === 0) return <Alert kind="info">Join a café to see your purchases here.</Alert>;

  const pending = purchases.isError && isApiError(purchases.error) && purchases.error.code === 'CUSTOMER_LINK_PENDING';
  return (
    <>
      <h2 className="mb-4 text-2xl font-semibold">Your purchases</h2>
      {memberships.length > 1 && (
        <div className="mb-4">
          <label htmlFor="cafe" className="mb-1 block text-sm font-medium">Café</label>
          <select id="cafe" value={selected ?? ''} onChange={(e) => { setPage(0); setParams({ cafe: e.target.value }); }}
            className="w-full rounded-md border border-gray-300 px-3 py-2 text-base">
            {memberships.map((m, n) => <option key={m.businessId} value={m.businessId}>{names.get(m.businessId) ?? `Café ${n + 1}`}</option>)}
          </select>
        </div>
      )}
      <Card title={names.get(selected ?? '') ?? 'Café'}>
        {(purchases.isPending || purchases.isFetching && !purchases.data) && !purchases.isError && <Spinner label="Loading your purchases…" />}
        {pending && <Alert kind="info">Your membership is still being set up. Please check again in a moment.</Alert>}
        {purchases.isError && !pending && <Alert>{errorMessage(purchases.error)}</Alert>}
        {purchases.data && purchases.data.items.length === 0 && (
          <p className="py-4 text-center text-sm text-muted">No purchases yet. They appear here when the café records them.</p>
        )}
        {purchases.data && purchases.data.items.length > 0 && (
          <ul className="divide-y divide-gray-100" aria-label="Purchases">
            {purchases.data.items.map((p) => (
              <li key={p.purchaseId} className="py-3">
                <div className="flex items-center justify-between">
                  <span className={`text-lg font-semibold ${p.status === 'CANCELLED' ? 'text-muted line-through' : ''}`}>{formatMoney(p.amount)}</span>
                  <span className={`rounded-full px-2 py-0.5 text-xs font-medium ${p.status === 'CANCELLED' ? 'bg-red-50 text-red-700' : 'bg-green-50 text-green-800'}`}>
                    {p.status === 'CANCELLED' ? 'Cancelled' : 'Completed'}
                  </span>
                </div>
                <p className="text-sm">{p.description ?? p.items.map((i) => `${i.quantity} × ${i.name}`).join(', ')}</p>
                <p className="text-xs text-muted">{formatDateTime(p.purchasedAt)}</p>
              </li>
            ))}
          </ul>
        )}
        {purchases.data && purchases.data.totalPages > 1 && (
          <nav className="mt-4 flex items-center justify-between text-sm" aria-label="Pages">
            <button type="button" className="rounded-md border px-3 py-2 disabled:opacity-50" disabled={page === 0} onClick={() => setPage(page - 1)}>Newer</button>
            <span>Page {page + 1} of {purchases.data.totalPages}</span>
            <button type="button" className="rounded-md border px-3 py-2 disabled:opacity-50" disabled={page + 1 >= purchases.data.totalPages} onClick={() => setPage(page + 1)}>Older</button>
          </nav>
        )}
      </Card>
    </>
  );
}
