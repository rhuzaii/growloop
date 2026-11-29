import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router';
import { Alert, Button } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import type { MyMission } from '../../lib/api/types';
import { formatDateTime } from '../../lib/format';
import { bonusStatus, goalText, METRIC_UNIT, rewardText } from './engagementLabels';
import { ProgressBar } from './ProgressBar';

/** One mission with server progress and, when allowed, a Join button. */
export function MissionItem({ mission: m, detail = false }: { mission: MyMission; detail?: boolean }) {
  const queryClient = useQueryClient();
  const [problem, setProblem] = useState<string | null>(null);
  const join = useMutation({
    mutationFn: () => api.joinMission(m.missionId),
    onSuccess: () => { setProblem(null); void queryClient.invalidateQueries({ queryKey: ['engagement'] }); },
    onError: (e) => setProblem(errorMessage(e)),
  });
  const reward = rewardText(m.outcome);
  const bonus = bonusStatus(m);
  return (
    <article aria-label={m.name} className="py-3">
      <div className="flex items-start justify-between gap-3">
        <div>
          {detail ? <h3 className="font-medium">{m.name}</h3>
            : <Link to={`/home/missions/${m.missionId}`} className="font-medium text-brand-700 underline">{m.name}</Link>}
          <p className="text-sm">{m.goals.map(goalText).join(' and ')}</p>
          {Number(m.minimumPurchaseAmount) > 0 && <p className="text-xs text-muted">Purchases of ₹{m.minimumPurchaseAmount} or more count</p>}
          {reward && <p className="text-xs text-muted">Reward: {reward}</p>}
        </div>
        {m.status === 'COMPLETED' && <span className="rounded-full bg-green-50 px-2 py-0.5 text-xs font-medium text-green-800">Completed</span>}
      </div>
      {problem && <Alert>{problem}</Alert>}
      {m.status === 'NOT_JOINED' ? (
        m.joinable ? <Button className="mt-2" disabled={join.isPending} onClick={() => join.mutate()}>{join.isPending ? 'Joining…' : 'Join mission'}</Button>
          : <p className="mt-1 text-xs text-muted">This mission is not open for joining.</p>
      ) : (
        <>
          <ProgressBar percent={m.progress.percent} label={`${m.name} progress`} />
          <ul className="text-xs text-muted">
            {m.progress.goals.map((g) => <li key={g.metric}>{g.current} of {g.target} {METRIC_UNIT[g.metric] ?? ''}</li>)}
          </ul>
        </>
      )}
      {detail && (
        <dl className="mt-3 text-sm">
          {m.description && <><dt className="text-muted">About</dt><dd className="mb-2">{m.description}</dd></>}
          <dt className="text-muted">Runs</dt><dd className="mb-2">{formatDateTime(m.startsAt)}{m.endsAt ? ` until ${formatDateTime(m.endsAt)}` : ''}</dd>
          {m.joinedAt && <><dt className="text-muted">Joined</dt><dd className="mb-2">{formatDateTime(m.joinedAt)}</dd></>}
          {m.participation === 'JOIN_REQUIRED' && <dd className="mb-2 text-xs text-muted">Only visits after you join count.</dd>}
          {m.completedAt && <><dt className="text-muted">Completed</dt><dd className="mb-2">{formatDateTime(m.completedAt)}</dd></>}
        </dl>
      )}
      {bonus && <p className="mt-1 text-xs">{bonus}</p>}
    </article>
  );
}
