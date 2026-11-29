import { useQuery } from '@tanstack/react-query';
import { Link, useSearchParams } from 'react-router';
import { Alert, Card, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage, isApiError } from '../../lib/api/problem';
import type { UnlockStatus } from '../../lib/api/types';
import { knownCafes } from '../../lib/cafes';
import { formatDateTime } from '../../lib/format';
import { pendingRetry } from '../home/retryPolicy';
import { cost, HINT, REDEMPTION, UNLOCK, valueLabel } from './rewardLabels';

const retry = (count: number, error: unknown) => isApiError(error) && error.retryable && count < pendingRetry.attempts;
const FILTERS: { value: UnlockStatus | ''; label: string }[] = [
  { value: '', label: 'All' }, { value: 'AVAILABLE', label: 'Unlocked' }, { value: 'REDEEMED', label: 'Redeemed' }, { value: 'EXPIRED', label: 'Expired' },
];

/** Rewards at one café: what you can get, your unlocked rewards (wallet) and your redemption history. */
export function RewardsPage() {
  const [params, setParams] = useSearchParams();
  const profile = useQuery({ queryKey: ['me'], queryFn: api.me, retry: false });
  const memberships = (profile.data?.memberships ?? []).filter((m) => m.membershipStatus === 'ACTIVE');
  const selected = params.get('cafe') ?? memberships[0]?.businessId ?? null;
  const filter = (params.get('show') ?? '') as UnlockStatus | '';
  const names = new Map(knownCafes().map((c) => [c.businessId, c.name]));
  const enabled = !!selected;
  const catalogue = useQuery({ queryKey: ['rewards', selected], queryFn: () => api.rewards(selected as string), enabled, retry,
    retryDelay: () => pendingRetry.delayMs });
  const wallet = useQuery({ queryKey: ['my-unlocks', selected, filter], queryFn: () => api.myUnlocks(selected as string, filter || undefined), enabled,
    retry, retryDelay: () => pendingRetry.delayMs });
  const history = useQuery({ queryKey: ['my-redemptions', selected], queryFn: () => api.myRedemptions(selected as string), enabled, retry,
    retryDelay: () => pendingRetry.delayMs });

  if (profile.isPending) return <Spinner />;
  if (profile.isError) return <Alert>{errorMessage(profile.error)}</Alert>;
  if (!selected) return <Alert kind="info">Join a café to start collecting rewards.</Alert>;
  const set = (key: string, value: string) => {
    const next = new URLSearchParams(params);
    if (value) next.set(key, value); else next.delete(key);
    setParams(next);
  };

  return (
    <>
      <h2 className="mb-4 text-2xl font-semibold">Rewards</h2>
      {memberships.length > 1 && (
        <div className="mb-4">
          <label htmlFor="cafe" className="mb-1 block text-sm font-medium">Café</label>
          <select id="cafe" value={selected} onChange={(e) => set('cafe', e.target.value)} className="w-full rounded-md border border-gray-300 px-3 py-2 text-base">
            {memberships.map((m, n) => <option key={m.businessId} value={m.businessId}>{names.get(m.businessId) ?? `Café ${n + 1}`}</option>)}
          </select>
        </div>
      )}

      <Card title="Available rewards">
        {catalogue.isPending && <Spinner label="Loading rewards…" />}
        {catalogue.isError && <Alert>{errorMessage(catalogue.error)}</Alert>}
        {catalogue.data && catalogue.data.items.length === 0 && <p className="text-sm text-muted">This café has no rewards right now.</p>}
        {catalogue.data && catalogue.data.items.length > 0 && (
          <ul className="divide-y divide-gray-100" aria-label="Available rewards">
            {catalogue.data.items.map((r) => (
              <li key={r.rewardId} className="py-3">
                <Link to={`/home/rewards/${r.rewardId}`} className="flex items-center justify-between gap-3">
                  <div>
                    <p className="font-medium">{r.name}</p>
                    <p className="text-sm text-muted">{valueLabel(r)} · {cost(r.loyaltyType, r.requiredBalance)}</p>
                    <p className={`text-xs ${r.eligibility.status === 'ELIGIBLE' ? 'font-medium text-green-800' : 'text-muted'}`}>
                      {r.eligibility.status === 'NEEDS_MORE_BALANCE'
                        ? `${cost(r.loyaltyType, r.eligibility.remaining)} to go`
                        : HINT[r.eligibility.status]}
                    </p>
                  </div>
                  <span aria-hidden="true" className="text-muted">›</span>
                </Link>
              </li>
            ))}
          </ul>
        )}
      </Card>

      <Card title="My rewards">
        <div role="group" aria-label="Show" className="mb-3 flex flex-wrap gap-2">
          {FILTERS.map((f) => (
            <button key={f.value} type="button" aria-pressed={filter === f.value} onClick={() => set('show', f.value)}
              className={`rounded-full border px-3 py-1 text-sm ${filter === f.value ? 'border-brand-700 bg-brand-50 font-medium' : 'border-gray-300'}`}>
              {f.label}
            </button>
          ))}
        </div>
        {wallet.isPending && <Spinner />}
        {wallet.isError && <Alert>{errorMessage(wallet.error)}</Alert>}
        {wallet.data && wallet.data.items.length === 0 && (
          <p className="text-sm text-muted">{filter ? 'Nothing here.' : 'Rewards you unlock appear here.'}</p>
        )}
        {wallet.data && wallet.data.items.length > 0 && (
          <ul className="divide-y divide-gray-100" aria-label="My rewards">
            {wallet.data.items.map((u) => (
              <li key={u.unlockId} className="flex items-center justify-between gap-3 py-3">
                <div>
                  <p className="font-medium">{u.reward.name}</p>
                  <p className="text-xs text-muted">
                    Unlocked {formatDateTime(u.unlockedAt)}
                    {u.rewardExpiresAt && u.status === 'AVAILABLE' ? ` · use by ${formatDateTime(u.rewardExpiresAt)}` : ''}
                  </p>
                </div>
                <div className="text-right text-sm">
                  <p>{UNLOCK[u.status]}</p>
                  {u.status === 'AVAILABLE' && <Link className="text-brand-700 underline" to={`/home/rewards/${u.reward.rewardId}`}>Redeem</Link>}
                  {u.status === 'IN_REDEMPTION' && u.redemptionId && <Link className="text-brand-700 underline" to={`/home/redemptions/${u.redemptionId}`}>Show code</Link>}
                </div>
              </li>
            ))}
          </ul>
        )}
      </Card>

      <Card title="Redemption history">
        {history.isPending && <Spinner />}
        {history.isError && <Alert>{errorMessage(history.error)}</Alert>}
        {history.data && history.data.items.length === 0 && <p className="text-sm text-muted">You have not redeemed a reward here yet.</p>}
        {history.data && history.data.items.length > 0 && (
          <ul className="divide-y divide-gray-100" aria-label="Redemption history">
            {history.data.items.map((r) => (
              <li key={r.redemptionId} className="py-3">
                <Link to={`/home/redemptions/${r.redemptionId}`} className="flex items-center justify-between gap-3">
                  <div>
                    <p className="font-medium">{r.reward.name}</p>
                    <p className="text-xs text-muted">{formatDateTime(r.redeemedAt ?? r.createdAt)} · {cost(r.reward.loyaltyType, r.amount)}</p>
                  </div>
                  <span className="text-sm">{REDEMPTION[r.status]}</span>
                </Link>
              </li>
            ))}
          </ul>
        )}
      </Card>
    </>
  );
}
