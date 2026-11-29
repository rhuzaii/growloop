import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { useSearchParams } from 'react-router';
import { Alert, Card, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage, isApiError } from '../../lib/api/problem';
import { knownCafes } from '../../lib/cafes';
import { formatDateTime, formatMoney } from '../../lib/format';
import { LoyaltySummary } from './LoyaltyCard';
import { pendingRetry } from './retryPolicy';
import { activityLabel, unit } from './loyaltyLabels';

const retry = (count: number, error: unknown) => isApiError(error) && error.retryable && count < pendingRetry.attempts;

/** The customer's loyalty at one café: program, progress and full activity history (read-only). */
export function LoyaltyPage() {
  const [params, setParams] = useSearchParams();
  const profile = useQuery({ queryKey: ['me'], queryFn: api.me, retry: false });
  const memberships = (profile.data?.memberships ?? []).filter((m) => m.membershipStatus === 'ACTIVE');
  const selected = params.get('cafe') ?? memberships[0]?.businessId ?? null;
  const [page, setPage] = useState(0);
  const names = new Map(knownCafes().map((c) => [c.businessId, c.name]));
  const loyalty = useQuery({ queryKey: ['my-loyalty', selected], queryFn: () => api.myLoyalty(selected as string), enabled: !!selected, retry,
    retryDelay: () => pendingRetry.delayMs });
  const program = useQuery({ queryKey: ['active-program', selected], queryFn: () => api.activeProgram(selected as string), enabled: !!selected, retry: false });
  const history = useQuery({ queryKey: ['my-loyalty-history', selected, page], queryFn: () => api.myLoyaltyHistory(selected as string, page),
    enabled: !!selected && loyalty.isSuccess, retry, retryDelay: () => pendingRetry.delayMs });

  if (profile.isPending) return <Spinner />;
  if (profile.isError) return <Alert>{errorMessage(profile.error)}</Alert>;
  if (!selected) return <Alert kind="info">Join a café to start collecting.</Alert>;
  const noProgram = loyalty.isError && isApiError(loyalty.error) && loyalty.error.code === 'NO_LOYALTY_PROGRAM';
  const type = loyalty.data?.loyaltyType ?? 'STAMPS';

  return (
    <>
      <h2 className="mb-4 text-2xl font-semibold">Your loyalty</h2>
      {memberships.length > 1 && (
        <div className="mb-4">
          <label htmlFor="cafe" className="mb-1 block text-sm font-medium">Café</label>
          <select id="cafe" value={selected} onChange={(e) => { setPage(0); setParams({ cafe: e.target.value }); }}
            className="w-full rounded-md border border-gray-300 px-3 py-2 text-base">
            {memberships.map((m, n) => <option key={m.businessId} value={m.businessId}>{names.get(m.businessId) ?? `Café ${n + 1}`}</option>)}
          </select>
        </div>
      )}
      <Card title={names.get(selected) ?? 'Café'}>
        {loyalty.isPending && <Spinner label="Loading your loyalty…" />}
        {noProgram && <p className="text-sm text-muted">This café has no loyalty program yet.</p>}
        {loyalty.isError && !noProgram && <Alert>{errorMessage(loyalty.error)}</Alert>}
        {loyalty.data && <LoyaltySummary loyalty={loyalty.data} businessId={selected} detailed />}
      </Card>
      {program.data && (
        <Card title="How you earn">
          <p className="text-sm">
            {program.data.earningRule.kind === 'ONE_STAMP_PER_ELIGIBLE_PURCHASE'
              ? `1 stamp for every purchase${Number(program.data.earningRule.minimumPurchaseAmount) > 0 ? ` of ${formatMoney(program.data.earningRule.minimumPurchaseAmount)} or more` : ''}.`
              : `${unit('POINTS', program.data.earningRule.pointsPerStep)} for every ${formatMoney(program.data.earningRule.amountStep)} you spend.`}
          </p>
          {program.data.description && <p className="mt-2 text-sm text-muted">{program.data.description}</p>}
          {program.data.termsAndConditions && <details className="mt-2 text-xs text-muted"><summary>Terms and conditions</summary>{program.data.termsAndConditions}</details>}
        </Card>
      )}
      {loyalty.data && (
        <Card title="Activity">
          {history.isPending && <Spinner />}
          {history.isError && <Alert>{errorMessage(history.error)}</Alert>}
          {history.data && history.data.items.length === 0 && <p className="text-sm text-muted">No activity yet. Your next purchase will appear here.</p>}
          {history.data && history.data.items.length > 0 && (
            <ul className="divide-y divide-gray-100" aria-label="Loyalty activity">
              {history.data.items.map((e) => (
                <li key={e.entryId} className="flex items-center justify-between py-3">
                  <div>
                    <p className="text-sm font-medium">{activityLabel(e)}</p>
                    <p className="text-xs text-muted">{formatDateTime(e.createdAt)}{e.reason ? ` · ${e.reason}` : ''}</p>
                  </div>
                  <span className={`text-base font-semibold ${e.delta < 0 ? 'text-red-700' : 'text-green-800'}`}>
                    {e.delta > 0 ? '+' : ''}{unit(type, e.delta)}
                  </span>
                </li>
              ))}
            </ul>
          )}
          {history.data && history.data.totalPages > 1 && (
            <nav className="mt-4 flex items-center justify-between text-sm" aria-label="Pages">
              <button type="button" className="rounded-md border px-3 py-2 disabled:opacity-50" disabled={page === 0} onClick={() => setPage(page - 1)}>Newer</button>
              <span>Page {page + 1} of {history.data.totalPages}</span>
              <button type="button" className="rounded-md border px-3 py-2 disabled:opacity-50" disabled={page + 1 >= history.data.totalPages} onClick={() => setPage(page + 1)}>Older</button>
            </nav>
          )}
        </Card>
      )}
    </>
  );
}
