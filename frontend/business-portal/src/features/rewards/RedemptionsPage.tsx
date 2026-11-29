import { useQuery } from '@tanstack/react-query';
import { type FormEvent, useState } from 'react';
import { Link, useNavigate, useSearchParams } from 'react-router';
import { Alert, Button, Card, Field, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import type { RedemptionStatus } from '../../lib/api/types';
import { endOfDayIst, formatDateTime, shortId, startOfDayIst } from '../../lib/format';
import { REDEMPTION_BADGE, REDEMPTION_STATUSES, redemptionLabel, requirementLabel } from './rewardFormat';

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** Business redemption history (OWNER, MANAGER): filters, lookup by redemption ID, customer names from Customer Service (D4). */
export function RedemptionsPage() {
  const navigate = useNavigate();
  const [params, setParams] = useSearchParams();
  const status = (params.get('status') ?? '') as RedemptionStatus | '';
  const rewardId = params.get('rewardId') ?? undefined;
  const from = params.get('from') ?? '';
  const to = params.get('to') ?? '';
  const page = Number(params.get('page') ?? '0');
  const [lookup, setLookup] = useState('');
  const [lookupError, setLookupError] = useState<string | undefined>();

  const list = useQuery({
    queryKey: ['redemptions', { status, rewardId, from, to, page }],
    queryFn: () => api.redemptions({ status: status || undefined, rewardId, from: from ? startOfDayIst(from) : undefined,
      to: to ? endOfDayIst(to) : undefined, page, size: 20 }),
  });
  const ids = [...new Set((list.data?.items ?? []).map((r) => r.customerId))];
  const customers = useQuery({ queryKey: ['customers-by-ids', ids], queryFn: () => api.customersByIds(ids), enabled: ids.length > 0 });
  const names = new Map((customers.data?.items ?? []).map((c) => [c.customerId, c.fullName]));

  const update = (changes: Record<string, string>) => {
    const next = new URLSearchParams(params);
    for (const [k, v] of Object.entries(changes)) {
      if (v) next.set(k, v); else next.delete(k);
    }
    if (!('page' in changes)) next.delete('page');
    setParams(next);
  };

  function find(e: FormEvent) {
    e.preventDefault();
    if (!UUID.test(lookup.trim())) {
      setLookupError('Enter the full redemption ID, for example 9c0d1e2f-3a4b-4c5d-8e6f-7a8b9c0d1e2f.');
      return;
    }
    void navigate(`/app/rewards/redemptions/${lookup.trim()}`);
  }

  return (
    <Card title="Redemptions" actions={<Link className="text-sm text-brand-700 underline" to="/app/rewards">Rewards</Link>}>
      <form className="mb-4 flex flex-wrap items-end gap-3" onSubmit={find} aria-label="Find a redemption">
        <div className="min-w-72 flex-1">
          <Field label="Redemption ID" value={lookup} onChange={(e) => { setLookup(e.target.value); setLookupError(undefined); }} error={lookupError} />
        </div>
        <Button type="submit" variant="secondary">Open</Button>
      </form>
      <div className="mb-4 flex flex-wrap items-end gap-3">
        <label className="text-sm">
          <span className="mb-1 block font-medium">Status</span>
          <select className="rounded-md border border-gray-300 px-3 py-2" value={status} onChange={(e) => update({ status: e.target.value })}>
            <option value="">All</option>
            {REDEMPTION_STATUSES.map((s) => <option key={s} value={s}>{redemptionLabel(s)}</option>)}
          </select>
        </label>
        <Field label="From" type="date" value={from} onChange={(e) => update({ from: e.target.value })} />
        <Field label="To" type="date" value={to} onChange={(e) => update({ to: e.target.value })} />
        {rewardId && <Button variant="secondary" onClick={() => update({ rewardId: '' })}>Show all rewards</Button>}
      </div>
      {list.isPending && <Spinner label="Loading redemptions…" />}
      {list.isError && <Alert>{errorMessage(list.error)}</Alert>}
      {list.data && list.data.items.length === 0 && <p className="text-sm text-muted">No redemptions match these filters.</p>}
      {list.data && list.data.items.length > 0 && (
        <table className="w-full text-left text-sm">
          <thead className="text-xs uppercase text-muted">
            <tr><th className="py-2">Requested</th><th className="py-2">Customer</th><th className="py-2">Reward</th><th className="py-2">Status</th><th className="py-2"><span className="sr-only">Open</span></th></tr>
          </thead>
          <tbody className="divide-y divide-gray-100">
            {list.data.items.map((r) => (
              <tr key={r.redemptionId}>
                <td className="py-2">{formatDateTime(r.createdAt)}</td>
                <td className="py-2">{names.get(r.customerId) ?? `Customer ${shortId(r.customerId)}`}</td>
                <td className="py-2">{r.reward.name} <span className="text-muted">({requirementLabel(r.reward.loyaltyType, r.amount)})</span></td>
                <td className="py-2"><span className={`rounded-full px-2 py-0.5 text-xs font-medium ${REDEMPTION_BADGE[r.status]}`}>{redemptionLabel(r.status)}</span></td>
                <td className="py-2"><Link className="text-brand-700 underline" to={`/app/rewards/redemptions/${r.redemptionId}`}>Details</Link></td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {list.data && list.data.totalPages > 1 && (
        <nav aria-label="Pages" className="mt-4 flex items-center gap-3 text-sm">
          <Button variant="secondary" disabled={page === 0} onClick={() => update({ page: String(page - 1) })}>Previous</Button>
          <span>Page {page + 1} of {list.data.totalPages}</span>
          <Button variant="secondary" disabled={page + 1 >= list.data.totalPages} onClick={() => update({ page: String(page + 1) })}>Next</Button>
        </nav>
      )}
    </Card>
  );
}
