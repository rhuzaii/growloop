import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router';
import { Alert, Button, Card, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import type { LoyaltyProgram } from '../../lib/api/types';
import { formatDateTime } from '../../lib/format';
import { ConfirmButton } from './ConfirmButton';
import { ActivityList } from './ActivityList';
import { ruleSummary, unit } from './loyaltyFormat';

/** Loyalty dashboard (OWNER, MANAGER): metrics, the program, its versions and recent activity. */
export function LoyaltyPage() {
  const summary = useQuery({ queryKey: ['loyalty-summary'], queryFn: api.loyaltySummary });
  const programs = useQuery({ queryKey: ['loyalty-programs'], queryFn: api.loyaltyPrograms });
  const recent = useQuery({ queryKey: ['loyalty-ledger', { size: 10 }], queryFn: () => api.loyaltyLedger({ size: 10 }) });

  if (programs.isPending) return <Spinner label="Loading loyalty…" />;
  if (programs.isError) return <Alert>{errorMessage(programs.error)}</Alert>;

  const list = programs.data;
  if (list.length === 0) {
    return (
      <Card title="Loyalty">
        <p className="mb-4 text-sm text-muted">You have no loyalty program yet. Create a stamp card or a points program; customers start earning once you activate it.</p>
        <Link to="/app/loyalty/programs/new"><Button>Create loyalty program</Button></Link>
      </Card>
    );
  }
  const s = summary.data;
  const type = list.find((p) => p.everActivated)?.type ?? list[0]?.type ?? 'STAMPS';
  return (
    <>
      {s && (
        <section aria-label="Loyalty metrics" className="mb-6 grid grid-cols-2 gap-3 md:grid-cols-4">
          <Metric label="Members with an account" value={String(s.accounts)} />
          <Metric label="Outstanding balance" value={unit(type, s.outstandingBalance)} />
          <Metric label="Awarded (30 days)" value={unit(type, s.last30Days.awarded)} />
          <Metric label="Reversed (30 days)" value={unit(type, s.last30Days.reversed)} />
        </section>
      )}
      {summary.isError && <Alert>{errorMessage(summary.error)}</Alert>}
      {list.map((p) => <ProgramCard key={p.programId} program={p} />)}
      <Card title="Recent loyalty activity" actions={<Link className="text-sm text-brand-700 underline" to="/app/loyalty/activity">All activity</Link>}>
        {recent.isPending && <Spinner />}
        {recent.isError && <Alert>{errorMessage(recent.error)}</Alert>}
        {recent.data && recent.data.items.length === 0 && <p className="text-sm text-muted">No loyalty activity yet. It appears when purchases are recorded.</p>}
        {recent.data && recent.data.items.length > 0 && <ActivityList entries={recent.data.items} />}
        <p className="mt-3 text-sm"><Link className="text-brand-700 underline" to="/app/loyalty/accounts">Customer loyalty accounts</Link></p>
      </Card>
    </>
  );
}

function Metric({ label, value }: { label: string; value: string }) {
  return (
    <div className="rounded-lg border border-gray-200 bg-white p-4">
      <p className="text-xs text-muted">{label}</p>
      <p className="text-xl font-semibold">{value}</p>
    </div>
  );
}

function ProgramCard({ program }: { program: LoyaltyProgram }) {
  const queryClient = useQueryClient();
  const [problem, setProblem] = useState<string | null>(null);
  const [success, setSuccess] = useState<string | null>(null);
  const detail = useQuery({ queryKey: ['loyalty-program', program.programId], queryFn: () => api.loyaltyProgram(program.programId) });
  const refresh = () => {
    void queryClient.invalidateQueries({ queryKey: ['loyalty-programs'] });
    void queryClient.invalidateQueries({ queryKey: ['loyalty-program', program.programId] });
    void queryClient.invalidateQueries({ queryKey: ['loyalty-summary'] });
  };
  const action = useMutation({
    mutationFn: (kind: 'activate' | 'deactivate' | 'delete') =>
      kind === 'activate' ? api.activateProgram(program.programId)
        : kind === 'deactivate' ? api.deactivateProgram(program.programId) : api.deleteProgram(program.programId),
    onSuccess: (_, kind) => {
      setProblem(null);
      setSuccess({ activate: 'Program activated. Customers now earn on new purchases.', deactivate: 'Program deactivated. Balances are kept.',
        delete: 'Draft deleted.' }[kind]);
      refresh();
    },
    onError: (e) => { setSuccess(null); setProblem(errorMessage(e)); },
  });
  const v = program.currentVersion;
  const badge = { ACTIVE: 'bg-green-50 text-green-800', INACTIVE: 'bg-gray-100 text-gray-700', DRAFT: 'bg-amber-50 text-amber-800' }[program.status];
  return (
    <Card title={v.name} actions={<span className={`rounded-full px-2 py-0.5 text-xs font-medium ${badge}`}>{program.status}</span>}>
      {problem && <Alert>{problem}</Alert>}
      {success && <Alert kind="success">{success}</Alert>}
      <dl className="mb-4 grid grid-cols-1 gap-3 text-sm sm:grid-cols-2">
        <div><dt className="text-muted">Type</dt><dd>{program.type === 'STAMPS' ? 'Stamp card' : 'Points'}</dd></div>
        <div><dt className="text-muted">Earning rule</dt><dd>{ruleSummary(v.earningRule)}</dd></div>
        <div><dt className="text-muted">Reward target</dt><dd>{unit(program.type, v.rewardThreshold)}</dd></div>
        <div><dt className="text-muted">Version</dt><dd>{v.versionNumber}{v.effectiveFrom ? `, in force since ${formatDateTime(v.effectiveFrom)}` : ' (draft)'}</dd></div>
        {v.description && <div className="sm:col-span-2"><dt className="text-muted">Description</dt><dd>{v.description}</dd></div>}
      </dl>
      <div className="flex flex-wrap gap-2">
        <Link to={`/app/loyalty/programs/${program.programId}/edit`}><Button variant="secondary">{program.everActivated ? 'Change rules (new version)' : 'Edit draft'}</Button></Link>
        {program.status !== 'ACTIVE' && (
          <ConfirmButton label="Activate" variant="primary" confirmLabel="Yes, activate" pending={action.isPending} onConfirm={() => action.mutate('activate')}
            question="Activate this program? Purchases from now on earn with these rules. Earlier purchases are not awarded." />
        )}
        {program.status === 'ACTIVE' && (
          <ConfirmButton label="Deactivate" variant="danger" confirmLabel="Yes, deactivate" pending={action.isPending} onConfirm={() => action.mutate('deactivate')}
            question="Deactivate this program? Customers stop earning; existing balances are kept and stay visible." />
        )}
        {program.status === 'DRAFT' && (
          <ConfirmButton label="Delete draft" variant="danger" confirmLabel="Yes, delete" pending={action.isPending} onConfirm={() => action.mutate('delete')}
            question="Delete this draft program?" />
        )}
      </div>
      {detail.data && detail.data.versions.length > 0 && (
        <details className="mt-4 text-sm">
          <summary className="cursor-pointer text-brand-700">Version history ({detail.data.versions.length})</summary>
          <table className="mt-2 w-full text-left">
            <thead className="text-xs uppercase text-muted"><tr><th className="py-1">Version</th><th className="py-1">Rule</th><th className="py-1">In force</th></tr></thead>
            <tbody className="divide-y divide-gray-100">
              {detail.data.versions.map((ver) => (
                <tr key={ver.programVersionId}>
                  <td className="py-1">{ver.versionNumber}</td>
                  <td className="py-1">{ruleSummary(ver.earningRule)}; target {ver.rewardThreshold}</td>
                  <td className="py-1">{ver.effectiveFrom ? `${formatDateTime(ver.effectiveFrom)} → ${ver.effectiveTo ? formatDateTime(ver.effectiveTo) : 'now'}` : 'Draft'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </details>
      )}
    </Card>
  );
}
