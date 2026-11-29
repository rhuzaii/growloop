import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { type FormEvent, useRef, useState } from 'react';
import { Alert, Button, Card, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage, isApiError } from '../../lib/api/problem';
import { useSession } from '../../lib/auth/session';
import { ActivityList } from './ActivityList';
import { unit } from './loyaltyFormat';

/** A customer's loyalty on their page: balance, progress, recent entries; OWNER/MANAGER may post an adjustment. */
export function CustomerLoyaltyCard({ customerId }: { customerId: string }) {
  const session = useSession();
  const canAdjust = session.role === 'OWNER' || session.role === 'MANAGER';
  const queryClient = useQueryClient();
  const account = useQuery({ queryKey: ['loyalty-account', customerId], queryFn: () => api.loyaltyAccount(customerId), retry: false });
  const [delta, setDelta] = useState('');
  const [reason, setReason] = useState('');
  const [problem, setProblem] = useState<string | null>(null);
  const [done, setDone] = useState<string | null>(null);
  const key = useRef(crypto.randomUUID());
  const adjust = useMutation({
    mutationFn: (body: { delta: number; reason: string }) => api.adjustLoyalty(key.current, { customerId, ...body }),
    onSuccess: (entry) => {
      key.current = crypto.randomUUID();
      setDone(`Adjustment posted. New balance: ${entry.balanceAfter}.`);
      setProblem(null);
      setDelta('');
      setReason('');
      void queryClient.invalidateQueries({ queryKey: ['loyalty-account', customerId] });
    },
    onError: (e) => { setDone(null); setProblem(errorMessage(e)); key.current = crypto.randomUUID(); },
  });

  if (account.isPending) return <Card title="Loyalty"><Spinner label="Loading loyalty…" /></Card>;
  if (account.isError) {
    const none = isApiError(account.error) && account.error.code === 'NO_LOYALTY_PROGRAM';
    return <Card title="Loyalty">{none ? <p className="text-sm text-muted">No loyalty program has been activated yet.</p> : <Alert>{errorMessage(account.error)}</Alert>}</Card>;
  }
  const a = account.data;
  const percent = Math.min(100, Math.max(0, Math.floor((100 * Math.max(a.availableBalance, 0)) / a.rewardThreshold)));

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const n = Number(delta);
    if (!Number.isInteger(n) || n === 0 || Math.abs(n) > 10000) return setProblem('Enter a whole number other than 0 (for example 1 or -1).');
    if (reason.trim().length < 5) return setProblem('Give a reason of at least 5 characters.');
    adjust.mutate({ delta: n, reason: reason.trim() });
  }

  return (
    <Card title="Loyalty">
      <p className="text-2xl font-semibold" data-testid="loyalty-balance">{unit(a.loyaltyType, a.balance)}</p>
      <div className="my-2 h-2 w-full rounded-full bg-gray-100" role="progressbar" aria-valuenow={percent} aria-valuemin={0} aria-valuemax={100} aria-label="Progress to reward">
        <div className="h-2 rounded-full bg-brand-600" style={{ width: `${percent}%` }} />
      </div>
      <p className="mb-4 text-xs text-muted">Reward target: {unit(a.loyaltyType, a.rewardThreshold)}</p>
      {a.recentEntries.length === 0 ? <p className="text-sm text-muted">No loyalty activity yet.</p> : <ActivityList entries={a.recentEntries} showCustomer={false} />}
      {canAdjust && (
        <form onSubmit={submit} className="mt-4 border-t border-gray-100 pt-4" aria-label="Adjust balance" noValidate>
          <p className="mb-2 text-sm font-medium">Adjust balance</p>
          {problem && <Alert>{problem}</Alert>}
          {done && <Alert kind="success">{done}</Alert>}
          <div className="grid gap-2 sm:grid-cols-[6rem_1fr_auto]">
            <input aria-label="Change" inputMode="numeric" placeholder="+1 or -1" value={delta} onChange={(e) => setDelta(e.target.value)}
              className="rounded-md border border-gray-300 px-3 py-2 text-sm" />
            <input aria-label="Reason" placeholder="Reason (required)" maxLength={500} value={reason} onChange={(e) => setReason(e.target.value)}
              className="rounded-md border border-gray-300 px-3 py-2 text-sm" />
            <Button type="submit" disabled={adjust.isPending}>{adjust.isPending ? 'Posting…' : 'Post adjustment'}</Button>
          </div>
          <p className="mt-1 text-xs text-muted">Adjustments are added as new entries; history is never edited.</p>
        </form>
      )}
    </Card>
  );
}
