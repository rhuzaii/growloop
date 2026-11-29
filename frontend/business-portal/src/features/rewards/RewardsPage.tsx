import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router';
import { Alert, Button, Card, Field, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import type { Reward, RewardStatus } from '../../lib/api/types';
import { formatDateTime } from '../../lib/format';
import { ConfirmButton } from '../loyalty/ConfirmButton';
import { REWARD_BADGE, requirementLabel, valueLabel } from './rewardFormat';

const STATUSES: (RewardStatus | '')[] = ['', 'ACTIVE', 'DRAFT', 'INACTIVE', 'ARCHIVED'];

/** Reward catalogue (OWNER, MANAGER): search, filter, activate, deactivate, archive and configuration history (R1–R3). */
export function RewardsPage() {
  const [status, setStatus] = useState<RewardStatus | ''>('');
  const [search, setSearch] = useState('');
  const [q, setQ] = useState('');
  const [page, setPage] = useState(0);
  const rewards = useQuery({
    queryKey: ['rewards', { status, q, page }],
    queryFn: () => api.rewards({ status: status || undefined, q: q || undefined, page, size: 20 }),
  });
  const programs = useQuery({ queryKey: ['loyalty-programs'], queryFn: api.loyaltyPrograms });
  const program = programs.data?.find((p) => p.everActivated);

  const items = rewards.data?.items ?? [];
  const threshold = program?.currentVersion.rewardThreshold;
  const thresholdMatched = items.some((r) => r.status === 'ACTIVE' && r.requiredBalance === threshold);

  return (
    <>
      <Card title="Rewards" actions={<Link to="/app/rewards/new"><Button>Create reward</Button></Link>}>
        {programs.data && !program && (
          <Alert kind="info">Activate a loyalty program first: rewards use its stamps or points. You can still prepare rewards as drafts.</Alert>
        )}
        {program && rewards.data && !status && !q && threshold !== undefined && !thresholdMatched && (
          <Alert kind="info">
            Your loyalty program shows customers a target of {requirementLabel(program.type, threshold)}, but no active reward needs exactly
            that many. Customers may expect a reward when they reach the target.
          </Alert>
        )}
        <form className="mb-4 flex flex-wrap items-end gap-3" role="search" onSubmit={(e) => { e.preventDefault(); setPage(0); setQ(search.trim()); }}>
          <div className="min-w-56 flex-1">
            <Field label="Search by name" value={search} onChange={(e) => setSearch(e.target.value)} placeholder="e.g. cappuccino" />
          </div>
          <label className="text-sm">
            <span className="mb-1 block font-medium">Status</span>
            <select className="rounded-md border border-gray-300 px-3 py-2" value={status}
              onChange={(e) => { setPage(0); setStatus(e.target.value as RewardStatus | ''); }}>
              {STATUSES.map((s) => <option key={s} value={s}>{s === '' ? 'All' : s.charAt(0) + s.slice(1).toLowerCase()}</option>)}
            </select>
          </label>
          <Button type="submit" variant="secondary">Search</Button>
        </form>
        {rewards.isPending && <Spinner label="Loading rewards…" />}
        {rewards.isError && <Alert>{errorMessage(rewards.error)}</Alert>}
        {rewards.data && items.length === 0 && (
          <p className="text-sm text-muted">
            {status || q ? 'No rewards match your search.' : 'No rewards yet. Create one, for example a free coffee for 5 stamps.'}
          </p>
        )}
        <p className="mt-2 text-sm"><Link className="text-brand-700 underline" to="/app/rewards/redemptions">Redemption history</Link></p>
      </Card>
      {items.map((r) => <RewardCard key={r.rewardId} reward={r} />)}
      {rewards.data && rewards.data.totalPages > 1 && (
        <nav aria-label="Pages" className="flex items-center gap-3 text-sm">
          <Button variant="secondary" disabled={page === 0} onClick={() => setPage(page - 1)}>Previous</Button>
          <span>Page {page + 1} of {rewards.data.totalPages}</span>
          <Button variant="secondary" disabled={page + 1 >= rewards.data.totalPages} onClick={() => setPage(page + 1)}>Next</Button>
        </nav>
      )}
    </>
  );
}

function RewardCard({ reward }: { reward: Reward }) {
  const queryClient = useQueryClient();
  const [problem, setProblem] = useState<string | null>(null);
  const [success, setSuccess] = useState<string | null>(null);
  const [showVersions, setShowVersions] = useState(false);
  const versions = useQuery({ queryKey: ['reward-versions', reward.rewardId], queryFn: () => api.rewardVersions(reward.rewardId), enabled: showVersions });
  const action = useMutation({
    mutationFn: (kind: 'activate' | 'deactivate' | 'archive') => api.rewardAction(reward.rewardId, kind),
    onSuccess: (_, kind) => {
      setProblem(null);
      setSuccess({ activate: 'Reward activated. Customers can now unlock and redeem it.', deactivate: 'Reward deactivated. Its history is kept.',
        archive: 'Reward archived. Its history is kept.' }[kind]);
      void queryClient.invalidateQueries({ queryKey: ['rewards'] });
      void queryClient.invalidateQueries({ queryKey: ['reward-versions', reward.rewardId] });
    },
    onError: (e) => { setSuccess(null); setProblem(errorMessage(e)); },
  });
  return (
    <Card title={reward.name} actions={<span className={`rounded-full px-2 py-0.5 text-xs font-medium ${REWARD_BADGE[reward.status]}`}>{reward.status}</span>}>
      {problem && <Alert>{problem}</Alert>}
      {success && <Alert kind="success">{success}</Alert>}
      <dl className="mb-4 grid grid-cols-1 gap-3 text-sm sm:grid-cols-3">
        <div><dt className="text-muted">Reward</dt><dd>{valueLabel(reward)}{reward.category ? ` · ${reward.category}` : ''}</dd></div>
        <div><dt className="text-muted">Costs</dt><dd>{requirementLabel(reward.loyaltyType, reward.requiredBalance)}</dd></div>
        <div><dt className="text-muted">Redemptions</dt><dd>{reward.redeemedCount}{reward.totalLimit !== null ? ` of ${reward.totalLimit}` : ''}</dd></div>
        <div><dt className="text-muted">Per customer</dt><dd>{reward.perCustomerLimit === null ? 'No limit' : `At most ${reward.perCustomerLimit}`}</dd></div>
        <div><dt className="text-muted">Available</dt><dd>{availability(reward)}</dd></div>
        <div><dt className="text-muted">Version</dt><dd>{reward.versionNumber}{reward.everActivated ? '' : ' (draft)'}</dd></div>
        {reward.description && <div className="sm:col-span-3"><dt className="text-muted">Description</dt><dd>{reward.description}</dd></div>}
      </dl>
      <div className="flex flex-wrap gap-2">
        {reward.status !== 'ARCHIVED' && (
          <Link to={`/app/rewards/${reward.rewardId}/edit`}>
            <Button variant="secondary">{reward.everActivated ? 'Change (new version)' : 'Edit draft'}</Button>
          </Link>
        )}
        {(reward.status === 'DRAFT' || reward.status === 'INACTIVE') && (
          <ConfirmButton label="Activate" variant="primary" confirmLabel="Yes, activate" pending={action.isPending} onConfirm={() => action.mutate('activate')}
            question="Activate this reward? Customers who reach the requirement from now on unlock it and can redeem it." />
        )}
        {reward.status === 'ACTIVE' && (
          <ConfirmButton label="Deactivate" variant="danger" confirmLabel="Yes, deactivate" pending={action.isPending} onConfirm={() => action.mutate('deactivate')}
            question="Deactivate this reward? New redemptions stop and codes already issued can no longer be redeemed." />
        )}
        {(reward.status === 'DRAFT' || reward.status === 'INACTIVE') && (
          <ConfirmButton label="Archive" variant="danger" confirmLabel="Yes, archive" pending={action.isPending} onConfirm={() => action.mutate('archive')}
            question="Archive this reward? It disappears for customers and cannot be activated again. Redemption history is kept." />
        )}
        <Link to={`/app/rewards/redemptions?rewardId=${reward.rewardId}`}><Button variant="secondary">Redemptions</Button></Link>
      </div>
      {reward.everActivated && (
        <details className="mt-4 text-sm" onToggle={(e) => setShowVersions((e.target as HTMLDetailsElement).open)}>
          <summary className="cursor-pointer text-brand-700">Configuration history ({reward.versionCount})</summary>
          {versions.isPending && showVersions && <Spinner />}
          {versions.isError && <Alert>{errorMessage(versions.error)}</Alert>}
          {versions.data && (
            <table className="mt-2 w-full text-left">
              <thead className="text-xs uppercase text-muted"><tr><th className="py-1">Version</th><th className="py-1">Reward</th><th className="py-1">In force</th></tr></thead>
              <tbody className="divide-y divide-gray-100">
                {versions.data.map((v) => (
                  <tr key={v.rewardVersionId}>
                    <td className="py-1">{v.versionNumber}</td>
                    <td className="py-1">{v.name}: {valueLabel(v)} for {requirementLabel(v.loyaltyType, v.requiredBalance)}</td>
                    <td className="py-1">{v.effectiveFrom ? `${formatDateTime(v.effectiveFrom)} → ${v.effectiveTo ? formatDateTime(v.effectiveTo) : 'now'}` : 'Draft'}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </details>
      )}
    </Card>
  );
}

function availability(r: Reward): string {
  if (!r.validFrom && !r.expiresAt) return 'Always';
  const from = r.validFrom ? `from ${formatDateTime(r.validFrom)}` : '';
  const to = r.expiresAt ? `until ${formatDateTime(r.expiresAt)}` : '';
  return [from, to].filter(Boolean).join(' ');
}
