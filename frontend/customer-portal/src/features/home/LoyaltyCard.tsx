import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import { Alert, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage, isApiError } from '../../lib/api/problem';
import type { MyLoyalty } from '../../lib/api/types';
import { pendingRetry } from './retryPolicy';
import { unit } from './loyaltyLabels';

/** Stamp card or points balance for one café, with progress to the reward target (computed by the server). */
export function LoyaltyCard({ businessId }: { businessId: string }) {
  const loyalty = useQuery({
    queryKey: ['my-loyalty', businessId],
    queryFn: () => api.myLoyalty(businessId),
    retry: (count, error) => isApiError(error) && error.retryable && count < pendingRetry.attempts,
    retryDelay: () => pendingRetry.delayMs,
  });
  if (loyalty.isPending) return <Spinner label="Loading your loyalty…" />;
  if (loyalty.isError) {
    if (isApiError(loyalty.error) && loyalty.error.code === 'NO_LOYALTY_PROGRAM') {
      return <p className="text-sm text-muted">This café has no loyalty program yet.</p>;
    }
    if (isApiError(loyalty.error) && loyalty.error.code === 'CUSTOMER_LINK_PENDING') {
      return <p className="text-sm text-muted">Your loyalty card is being set up…</p>;
    }
    return <Alert>{errorMessage(loyalty.error)}</Alert>;
  }
  return <LoyaltySummary loyalty={loyalty.data} businessId={businessId} />;
}

export function LoyaltySummary({ loyalty, businessId, detailed = false }: { loyalty: MyLoyalty; businessId: string; detailed?: boolean }) {
  const { progress } = loyalty;
  return (
    <div aria-label={`${loyalty.programName} loyalty`}>
      <p className="text-sm font-medium">{loyalty.programName}</p>
      {loyalty.programStatus === 'INACTIVE' && <p className="text-xs text-amber-700">Earning is paused by the café. Your balance is kept.</p>}
      {loyalty.loyaltyType === 'STAMPS' ? <StampCard current={progress.current} target={progress.target} /> : (
        <p className="my-2 text-3xl font-semibold" data-testid="points-balance">{unit('POINTS', loyalty.balance)}</p>
      )}
      {loyalty.loyaltyType === 'POINTS' && (
        <div className="my-2 h-2 w-full rounded-full bg-gray-100" role="progressbar" aria-label="Progress to your reward" aria-valuenow={progress.percent}
          aria-valuemin={0} aria-valuemax={100}>
          <div className="h-2 rounded-full bg-brand-600" style={{ width: `${progress.percent}%` }} />
        </div>
      )}
      <p className="text-sm" data-testid="next-milestone">
        {progress.remaining === 0 ? `You have reached ${unit(loyalty.loyaltyType, progress.target)}: ask about your reward!`
          : `${unit(loyalty.loyaltyType, progress.remaining)} to go until ${unit(loyalty.loyaltyType, progress.target)}.`}
      </p>
      {loyalty.balance < 0 && <p className="text-xs text-muted">Your balance is below zero after a cancelled purchase; new purchases will offset it.</p>}
      {!detailed && <Link className="mt-2 inline-block text-sm text-brand-700 underline" to={`/home/loyalty?cafe=${businessId}`}>Loyalty details and history</Link>}
    </div>
  );
}

/** One circle per stamp up to the target; filled circles are earned stamps. */
export function StampCard({ current, target }: { current: number; target: number }) {
  const shown = Math.min(target, 30);
  return (
    <div className="my-2">
      <ol className="flex flex-wrap gap-2" aria-label={`Stamp card: ${Math.min(current, target)} of ${target} stamps`}>
        {Array.from({ length: shown }, (_, i) => (
          <li key={i} aria-hidden="true"
            className={`flex h-9 w-9 items-center justify-center rounded-full border-2 text-sm ${i < current ? 'border-brand-600 bg-brand-600 text-white' : 'border-gray-300'}`}>
            {i < current ? '★' : i + 1}
          </li>
        ))}
      </ol>
      <p className="mt-1 text-sm font-semibold" data-testid="stamp-count">{Math.min(current, target)} / {target} stamps</p>
    </div>
  );
}
