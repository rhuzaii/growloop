import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { Link, useLocation, useParams } from 'react-router';
import { Alert, Button, Card, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import type { RedemptionStatus } from '../../lib/api/types';
import { formatDateTime } from '../../lib/format';
import { CodeQr } from './CodeQr';
import { cost, countdown, REDEMPTION, valueLabel } from './rewardLabels';

const OPEN: RedemptionStatus[] = ['RESERVING', 'ISSUED', 'REDEEMING', 'RELEASING'];

/**
 * A redemption: the one-time code with a QR and expiry countdown while it is ISSUED, then the live status. The code is
 * kept only in memory (it is never stored by the server either); after a reload the customer asks for a new code, which
 * invalidates the old one. The customer can never mark a reward as redeemed — only staff can complete it.
 */
export function RedemptionPage() {
  const { redemptionId = '' } = useParams();
  const location = useLocation();
  const queryClient = useQueryClient();
  const [code, setCode] = useState<string | null>((location.state as { code?: string } | null)?.code ?? null);
  const [problem, setProblem] = useState<string | null>(null);
  const redemption = useQuery({
    queryKey: ['my-redemption', redemptionId], queryFn: () => api.myRedemption(redemptionId),
    refetchInterval: (q) => (q.state.data && OPEN.includes(q.state.data.status) ? 3000 : false),
  });
  const newCode = useMutation({
    mutationFn: () => api.newCode(redemptionId),
    onSuccess: (data) => { setCode(data.code); setProblem(null); },
    onError: (e) => setProblem(errorMessage(e)),
  });
  const cancel = useMutation({
    mutationFn: () => api.cancelRedemption(redemptionId),
    onSuccess: () => {
      setCode(null);
      void queryClient.invalidateQueries({ queryKey: ['my-redemption', redemptionId] });
      void queryClient.invalidateQueries({ queryKey: ['rewards'] });
      void queryClient.invalidateQueries({ queryKey: ['my-unlocks'] });
    },
    onError: (e) => setProblem(errorMessage(e)),
  });
  const [confirming, setConfirming] = useState(false);
  const r = redemption.data;
  const remaining = useCountdown(r?.status === 'ISSUED' ? r.expiresAt ?? null : null);
  const shownCode = r?.status === 'ISSUED' ? code : null; // a code is only meaningful while ISSUED

  if (redemption.isPending) return <Spinner label="Loading your reward…" />;
  if (redemption.isError) return <Alert>{errorMessage(redemption.error)}</Alert>;
  if (!r) return null;
  const expired = r.status === 'EXPIRED' || (r.status === 'ISSUED' && remaining === 0);

  return (
    <Card title={r.reward.name}>
      {problem && <Alert>{problem}</Alert>}
      <p className="mb-3 text-sm text-muted">{valueLabel(r.reward)} · {cost(r.reward.loyaltyType, r.amount)}</p>
      <p className="mb-4 text-sm font-medium" role="status">{expired ? REDEMPTION.EXPIRED : REDEMPTION[r.status]}</p>

      {r.status === 'RESERVING' && <Spinner label="Reserving your stamps or points… this can take a moment." />}

      {r.status === 'ISSUED' && !expired && (
        <section aria-label="Your code" className="mb-4 text-center">
          {shownCode ? (
            <>
              <p className="mb-2 font-mono text-4xl font-bold tracking-widest" aria-label={`Code ${shownCode.split('').join(' ')}`}>{shownCode}</p>
              <CodeQr code={shownCode} />
            </>
          ) : (
            <Button onClick={() => newCode.mutate()} disabled={newCode.isPending}>{newCode.isPending ? 'Getting a code…' : 'Show my code'}</Button>
          )}
          <p className="mt-3 text-sm" aria-live="polite">Expires in {countdown(remaining)}{r.expiresAt ? ` (${formatDateTime(r.expiresAt)})` : ''}</p>
          <ol className="mt-3 list-decimal space-y-1 pl-5 text-left text-sm">
            <li>Show this code to the staff at the counter.</li>
            <li>Staff check it and confirm the redemption.</li>
            <li>This page shows “Redeemed” when it is done.</li>
          </ol>
          {r.reward.redemptionInstructions && <p className="mt-3 rounded-md bg-gray-50 p-3 text-left text-sm">{r.reward.redemptionInstructions}</p>}
        </section>
      )}

      {r.status === 'REDEEMING' && <Alert kind="info">The café is confirming your redemption. This usually takes a few seconds.</Alert>}
      {r.status === 'REDEEMED' && <Alert kind="success">Enjoy! Redeemed {r.redeemedAt ? formatDateTime(r.redeemedAt) : ''}.</Alert>}
      {expired && <Alert kind="info">This code expired before it was used. Your stamps or points have been returned; you can request the reward again.</Alert>}
      {r.status === 'CANCELLED' && <Alert kind="info">You cancelled this redemption. Your stamps or points have been returned.</Alert>}
      {r.status === 'FAILED' && (
        <Alert>{r.failureCode === 'INSUFFICIENT_AVAILABLE_BALANCE' ? 'You did not have enough stamps or points for this reward.'
          : 'This reward could not be reserved. Nothing was used from your balance. Please try again.'}</Alert>
      )}
      {r.status === 'NEEDS_REVIEW' && <Alert kind="info">The café is checking this redemption. Please ask the staff.</Alert>}

      {r.status === 'ISSUED' && !expired && (
        confirming ? (
          <div role="alertdialog" aria-label="Cancel redemption" className="rounded-md border border-amber-200 bg-amber-50 p-3 text-sm">
            <p className="mb-2 font-medium">Cancel this code? Your stamps or points are returned and the code stops working.</p>
            <div className="flex gap-2">
              <Button variant="secondary" disabled={cancel.isPending} onClick={() => setConfirming(false)}>Keep it</Button>
              <Button variant="danger" disabled={cancel.isPending} onClick={() => cancel.mutate()}>{cancel.isPending ? 'Cancelling…' : 'Yes, cancel'}</Button>
            </div>
          </div>
        ) : <Button variant="secondary" onClick={() => setConfirming(true)}>Cancel</Button>
      )}
      <p className="mt-4 text-sm"><Link className="text-brand-700 underline" to="/home/rewards">Back to rewards</Link></p>
    </Card>
  );
}

/** Seconds left until {@code until}, ticking once per second (0 when there is no deadline). */
function useCountdown(until: string | null): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const id = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(id);
  }, []);
  return until ? Math.max(0, Math.ceil((new Date(until).getTime() - now) / 1000)) : 0;
}
