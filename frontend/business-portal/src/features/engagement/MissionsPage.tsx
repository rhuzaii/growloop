import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router';
import { Alert, Button, Card, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import type { Mission, MissionStatus } from '../../lib/api/types';
import { formatDateTime, formatMoney, shortId } from '../../lib/format';
import { ConfirmButton } from '../loyalty/ConfirmButton';
import { goalText, STATUS_BADGE } from './engagementFormat';

const STATUSES: (MissionStatus | '')[] = ['', 'ACTIVE', 'DRAFT', 'PAUSED', 'ENDED', 'ARCHIVED'];

/** Missions (OWNER, MANAGER): list, activate, pause, end, archive, participants. Progress is computed by the server. */
export function MissionsPage() {
  const [status, setStatus] = useState<MissionStatus | ''>('');
  const missions = useQuery({ queryKey: ['missions', status], queryFn: () => api.missions({ status: status || undefined, size: 50 }) });
  return (
    <>
      <Card title="Missions" actions={<Link to="/app/engagement/missions/new"><Button>Create mission</Button></Link>}>
        <p className="mb-3 text-sm"><Link className="text-brand-700 underline" to="/app/engagement">Engagement overview</Link></p>
        <label className="mb-4 block text-sm">
          <span className="mb-1 block font-medium">Status</span>
          <select className="rounded-md border border-gray-300 px-3 py-2" value={status} onChange={(e) => setStatus(e.target.value as MissionStatus | '')}>
            {STATUSES.map((s) => <option key={s} value={s}>{s === '' ? 'All' : s.charAt(0) + s.slice(1).toLowerCase()}</option>)}
          </select>
        </label>
        {missions.isPending && <Spinner label="Loading missions…" />}
        {missions.isError && <Alert>{errorMessage(missions.error)}</Alert>}
        {missions.data && missions.data.items.length === 0 && <p className="text-sm text-muted">No missions yet. Create one, for example "Visit 3 times this month".</p>}
      </Card>
      {missions.data?.items.map((m) => <MissionCard key={m.missionId} mission={m} />)}
    </>
  );
}

function MissionCard({ mission: m }: { mission: Mission }) {
  const queryClient = useQueryClient();
  const [problem, setProblem] = useState<string | null>(null);
  const [success, setSuccess] = useState<string | null>(null);
  const [showPeople, setShowPeople] = useState(false);
  const people = useQuery({ queryKey: ['mission-participants', m.missionId], queryFn: () => api.missionParticipants(m.missionId), enabled: showPeople });
  const ids = (people.data?.items ?? []).map((p) => p.customerId);
  const customers = useQuery({ queryKey: ['customers-by-ids', ids], queryFn: () => api.customersByIds(ids), enabled: ids.length > 0 });
  const names = new Map((customers.data?.items ?? []).map((c) => [c.customerId, c.fullName]));
  const action = useMutation({
    mutationFn: (a: 'activate' | 'pause' | 'end' | 'archive') => api.missionAction(m.missionId, a),
    onSuccess: (_, a) => {
      setProblem(null);
      setSuccess({ activate: 'Mission active. Customers can see it now.', pause: 'Mission paused. Progress is kept; nobody completes until you resume.',
        end: 'Mission ended. Completions are kept.', archive: 'Mission archived.' }[a]);
      void queryClient.invalidateQueries({ queryKey: ['missions'] });
    },
    onError: (e) => { setSuccess(null); setProblem(errorMessage(e)); },
  });
  return (
    <Card title={m.name} actions={<span className={`rounded-full px-2 py-0.5 text-xs font-medium ${STATUS_BADGE[m.status]}`}>{m.status}</span>}>
      {problem && <Alert>{problem}</Alert>}
      {success && <Alert kind="success">{success}</Alert>}
      <dl className="mb-4 grid grid-cols-1 gap-3 text-sm sm:grid-cols-3">
        <div className="sm:col-span-2"><dt className="text-muted">Goal</dt><dd>{m.goals.map(goalText).join(' and ')}</dd></div>
        <div><dt className="text-muted">Counts purchases from</dt><dd>{formatMoney(m.minimumPurchaseAmount)}</dd></div>
        <div><dt className="text-muted">Runs</dt><dd>{formatDateTime(m.startsAt)}{m.endsAt ? ` → ${formatDateTime(m.endsAt)}` : ', no end date'}</dd></div>
        <div><dt className="text-muted">Joining</dt><dd>{m.participation === 'AUTO' ? 'Automatic' : 'Customers join'}{m.maxParticipants ? `, max ${m.maxParticipants}` : ''}</dd></div>
        <div><dt className="text-muted">Reward</dt><dd>{m.outcome.kind === 'LOYALTY_BONUS' ? `${m.outcome.amount} bonus stamps or points` : 'Badge progress only'}</dd></div>
        <div><dt className="text-muted">Participants</dt><dd>{m.participants}</dd></div>
        <div><dt className="text-muted">Completed</dt><dd>{m.completions}</dd></div>
      </dl>
      <div className="flex flex-wrap gap-2">
        {(m.status === 'DRAFT' || m.status === 'ACTIVE' || m.status === 'PAUSED') && (
          <Link to={`/app/engagement/missions/${m.missionId}/edit`}><Button variant="secondary">{m.everActivated ? 'Edit details' : 'Edit draft'}</Button></Link>
        )}
        {(m.status === 'DRAFT' || m.status === 'PAUSED') && (
          <ConfirmButton label={m.status === 'PAUSED' ? 'Resume' : 'Activate'} variant="primary" confirmLabel="Yes, activate" pending={action.isPending}
            onConfirm={() => action.mutate('activate')} question="Activate this mission? Its goals cannot change afterwards." />
        )}
        {m.status === 'ACTIVE' && (
          <ConfirmButton label="Pause" confirmLabel="Yes, pause" pending={action.isPending} onConfirm={() => action.mutate('pause')}
            question="Pause this mission? Progress is still recorded, but nobody completes it until you resume." />
        )}
        {(m.status === 'ACTIVE' || m.status === 'PAUSED') && (
          <ConfirmButton label="End" variant="danger" confirmLabel="Yes, end" pending={action.isPending} onConfirm={() => action.mutate('end')}
            question="End this mission? Customers can no longer progress. Completions are kept." />
        )}
        {(m.status === 'DRAFT' || m.status === 'ENDED') && (
          <ConfirmButton label="Archive" variant="danger" confirmLabel="Yes, archive" pending={action.isPending} onConfirm={() => action.mutate('archive')}
            question="Archive this mission? History is kept." />
        )}
        <Button variant="secondary" onClick={() => setShowPeople(!showPeople)}>{showPeople ? 'Hide participants' : 'View participants'}</Button>
      </div>
      {showPeople && (
        <div className="mt-4">
          {people.isPending && <Spinner />}
          {people.isError && <Alert>{errorMessage(people.error)}</Alert>}
          {people.data && people.data.items.length === 0 && <p className="text-sm text-muted">No participants yet.</p>}
          {people.data && people.data.items.length > 0 && (
            <table className="w-full text-left text-sm" aria-label={`Participants of ${m.name}`}>
              <thead className="text-xs uppercase text-muted"><tr><th className="py-2">Customer</th><th>Progress</th><th>Status</th><th>Bonus</th></tr></thead>
              <tbody className="divide-y divide-gray-100">
                {people.data.items.map((p) => (
                  <tr key={p.customerId}>
                    <td className="py-2">{names.get(p.customerId) ?? `Customer ${shortId(p.customerId)}`}</td>
                    <td>{p.progress.goals.map((g) => `${g.current}/${g.target}`).join(', ')} ({p.progress.percent}%)</td>
                    <td>{p.status === 'COMPLETED' ? `Completed ${p.completedAt ? formatDateTime(p.completedAt) : ''}` : 'In progress'}</td>
                    <td>{p.outcomeStatus === 'NONE' ? '—' : p.outcomeStatus.toLowerCase()}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </div>
      )}
    </Card>
  );
}
