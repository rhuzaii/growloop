import { useQuery } from '@tanstack/react-query';
import { Link, useParams } from 'react-router';
import { Alert, Card, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import { formatDateTime, shortId } from '../../lib/format';
import { REDEMPTION_BADGE, redemptionLabel, requirementLabel, valueLabel } from './rewardFormat';

const ACTOR: Record<string, string> = { CUSTOMER: 'Customer', STAFF: 'Staff', SYSTEM: 'GrowLoop' };

/** One redemption with its customer, reward version and full lifecycle history (R13). */
export function RedemptionDetailPage() {
  const { redemptionId = '' } = useParams();
  const redemption = useQuery({ queryKey: ['redemption', redemptionId], queryFn: () => api.redemption(redemptionId) });
  const customerId = redemption.data?.customerId;
  const customer = useQuery({ queryKey: ['customer', customerId], queryFn: () => api.customer(customerId as string), enabled: !!customerId });

  if (redemption.isPending) return <Spinner label="Loading redemption…" />;
  if (redemption.isError) return <Alert>{errorMessage(redemption.error)}</Alert>;
  const r = redemption.data;
  return (
    <Card title={`Redemption ${shortId(r.redemptionId)}`}
      actions={<span className={`rounded-full px-2 py-0.5 text-xs font-medium ${REDEMPTION_BADGE[r.status]}`}>{redemptionLabel(r.status)}</span>}>
      {r.status === 'NEEDS_REVIEW' && <Alert>This redemption needs review: the loyalty debit could not be confirmed. Contact support with the ID below.</Alert>}
      {r.status === 'REDEEMING' && <Alert kind="info">The loyalty debit is still being completed. Do not hand over the reward until it shows Redeemed.</Alert>}
      <dl className="mb-4 grid grid-cols-1 gap-3 text-sm sm:grid-cols-2">
        <div><dt className="text-muted">Customer</dt><dd>
          {customer.data ? <Link className="text-brand-700 underline" to={`/app/customers/${r.customerId}`}>{customer.data.fullName}</Link>
            : `Customer ${shortId(r.customerId)}`}
        </dd></div>
        <div><dt className="text-muted">Reward</dt><dd>{r.reward.name} ({valueLabel(r.reward)})</dd></div>
        <div><dt className="text-muted">Cost</dt><dd>{requirementLabel(r.reward.loyaltyType, r.amount)}</dd></div>
        <div><dt className="text-muted">Requested</dt><dd>{formatDateTime(r.createdAt)}</dd></div>
        {r.expiresAt && <div><dt className="text-muted">Code expires</dt><dd>{formatDateTime(r.expiresAt)}</dd></div>}
        {r.redeemedAt && <div><dt className="text-muted">Redeemed</dt><dd>{formatDateTime(r.redeemedAt)}</dd></div>}
        {r.failureCode && <div><dt className="text-muted">Reason</dt><dd>{r.failureCode}</dd></div>}
        <div className="sm:col-span-2"><dt className="text-muted">Redemption ID</dt><dd className="font-mono text-xs">{r.redemptionId}</dd></div>
      </dl>
      {r.history.length > 0 && (
        <>
          <h3 className="mb-2 text-sm font-semibold">History</h3>
          <ol className="space-y-1 text-sm" aria-label="Redemption history">
            {r.history.map((h, i) => (
              <li key={`${h.at}-${i}`}>
                {formatDateTime(h.at)}: {h.fromStatus ? `${redemptionLabel(h.fromStatus)} → ` : ''}{redemptionLabel(h.toStatus)}
                <span className="text-muted"> · {ACTOR[h.actorType] ?? h.actorType}{h.reason ? ` · ${h.reason}` : ''}</span>
              </li>
            ))}
          </ol>
        </>
      )}
      <p className="mt-4 text-sm"><Link className="text-brand-700 underline" to="/app/rewards/redemptions">All redemptions</Link></p>
    </Card>
  );
}
