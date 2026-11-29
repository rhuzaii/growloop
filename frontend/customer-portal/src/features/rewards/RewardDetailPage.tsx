import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useRef, useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { Alert, Button, Card, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage, isApiError } from '../../lib/api/problem';
import type { IssuedRedemption } from '../../lib/api/types';
import { formatDateTime } from '../../lib/format';
import { cost, HINT, valueLabel } from './rewardLabels';

/**
 * One reward: what it is, what it costs, when it is available and whether you can redeem it now (a hint). Requesting
 * it asks the server, which reserves your balance with Loyalty; the code is shown on the next page and kept only in memory.
 */
export function RewardDetailPage() {
  const { rewardId = '' } = useParams();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [problem, setProblem] = useState<string | null>(null);
  const key = useRef<string | null>(null);
  const reward = useQuery({ queryKey: ['reward', rewardId], queryFn: () => api.reward(rewardId), retry: false });
  const request = useMutation({
    mutationFn: () => {
      key.current ??= crypto.randomUUID(); // the same key on a retry: never a second redemption (ADR-011)
      return api.requestRedemption(key.current, rewardId);
    },
    onSuccess: ({ data, status }) => {
      key.current = null;
      void queryClient.invalidateQueries({ queryKey: ['rewards'] });
      void queryClient.invalidateQueries({ queryKey: ['my-unlocks'] });
      void queryClient.invalidateQueries({ queryKey: ['my-redemptions'] });
      const issued = status === 201 ? (data as IssuedRedemption) : null;
      void navigate(`/home/redemptions/${data.redemptionId}`, { state: issued ? { code: issued.code } : null });
    },
    onError: (e) => {
      if (!(isApiError(e) && e.retryable)) key.current = null;
      setProblem(errorMessage(e));
    },
  });

  if (reward.isPending) return <Spinner label="Loading reward…" />;
  if (reward.isError) {
    return (
      <>
        <Alert>{isApiError(reward.error) && reward.error.status === 404 ? 'This reward is no longer available.' : errorMessage(reward.error)}</Alert>
        <Link className="text-sm text-brand-700 underline" to="/home/rewards">Back to rewards</Link>
      </>
    );
  }
  const r = reward.data;
  const e = r.eligibility;
  const percent = Math.min(100, Math.floor((100 * Math.max(e.projectedBalance, 0)) / e.requiredBalance));
  return (
    <Card title={r.name}>
      {problem && <Alert>{problem}</Alert>}
      <p className="mb-1 text-lg font-semibold">{valueLabel(r)}</p>
      {r.description && <p className="mb-3 text-sm text-muted">{r.description}</p>}
      <dl className="mb-4 space-y-2 text-sm">
        <div><dt className="inline text-muted">Costs: </dt><dd className="inline">{cost(r.loyaltyType, r.requiredBalance)}</dd></div>
        <div><dt className="inline text-muted">You have: </dt><dd className="inline">{cost(r.loyaltyType, Math.max(e.projectedBalance, 0))}</dd></div>
        {(r.validFrom || r.expiresAt) && (
          <div><dt className="inline text-muted">Available: </dt><dd className="inline">
            {r.validFrom ? `from ${formatDateTime(r.validFrom)} ` : ''}{r.expiresAt ? `until ${formatDateTime(r.expiresAt)}` : ''}
          </dd></div>
        )}
        {r.perCustomerLimit !== null && (
          <div><dt className="inline text-muted">Limit: </dt><dd className="inline">{r.perCustomerLimit} per customer (you have used {e.redeemedByCustomer})</dd></div>
        )}
      </dl>
      <div className="mb-4" aria-label="Progress" role="progressbar" aria-valuemin={0} aria-valuemax={100} aria-valuenow={percent}>
        <div className="h-2 rounded-full bg-gray-100"><div className="h-2 rounded-full bg-brand-600" style={{ width: `${percent}%` }} /></div>
        <p className="mt-1 text-xs text-muted">
          {e.status === 'NEEDS_MORE_BALANCE' ? `${cost(r.loyaltyType, e.remaining)} to go` : HINT[e.status]}
        </p>
      </div>
      {r.redemptionInstructions && <p className="mb-4 rounded-md bg-gray-50 p-3 text-sm">{r.redemptionInstructions}</p>}
      {e.status === 'REDEMPTION_OPEN' && e.openRedemptionId ? (
        <Link to={`/home/redemptions/${e.openRedemptionId}`}><Button>Show my code</Button></Link>
      ) : (
        <Button disabled={e.status !== 'ELIGIBLE' || request.isPending} onClick={() => { setProblem(null); request.mutate(); }}>
          {request.isPending ? 'Getting your code…' : 'Redeem'}
        </Button>
      )}
      <p className="mt-3 text-xs text-muted">The café confirms every redemption. Your stamps or points are reserved now and used only when staff complete the redemption.</p>
      <p className="mt-4 text-sm"><Link className="text-brand-700 underline" to="/home/rewards">Back to rewards</Link></p>
    </Card>
  );
}
