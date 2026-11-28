import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useRef, useState } from 'react';
import { Link, useParams } from 'react-router';
import { Alert, Button, Card, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage, isApiError } from '../../lib/api/problem';
import type { CancelReasonCode } from '../../lib/api/types';
import { useSession } from '../../lib/auth/session';
import { CANCEL_REASONS, formatDateTime, formatMoney, reasonLabel } from '../../lib/format';
import { useCustomerNames, useStaffNames } from './hooks';
import { StatusBadge } from './shared';

/** One purchase. OWNER/MANAGER may cancel it (ADR-010 §5); STAFF never see the action and the server refuses it anyway. */
export function PurchaseDetailPage() {
  const { purchaseId = '' } = useParams();
  const session = useSession();
  const canCancel = session.role === 'OWNER' || session.role === 'MANAGER';
  const purchase = useQuery({ queryKey: ['purchase', purchaseId], queryFn: () => api.purchase(purchaseId) });
  const names = useCustomerNames(purchase.data ? [purchase.data.customerId] : []);
  const staffName = useStaffNames();

  if (purchase.isPending) return <Spinner label="Loading purchase…" />;
  if (purchase.isError) {
    const notFound = isApiError(purchase.error) && (purchase.error.status === 404 || purchase.error.status === 400);
    return (
      <Card title="Purchase">
        <Alert>{notFound ? 'This purchase does not exist in this café.' : errorMessage(purchase.error)}</Alert>
        <Link className="text-brand-700 underline" to="/app/purchases">Back to purchases</Link>
      </Card>
    );
  }
  const p = purchase.data;
  return (
    <>
      <Card title="Purchase" actions={<StatusBadge status={p.status} />}>
        <dl className="grid grid-cols-1 gap-3 text-sm sm:grid-cols-2">
          <div><dt className="text-muted">Amount</dt><dd className="text-xl font-semibold">{formatMoney(p.amount)}</dd></div>
          <div><dt className="text-muted">Date and time</dt><dd>{formatDateTime(p.purchasedAt)}</dd></div>
          <div>
            <dt className="text-muted">Customer</dt>
            <dd><Link className="text-brand-700 underline" to={`/app/customers/${p.customerId}`}>{names.get(p.customerId) ?? 'View customer'}</Link></dd>
          </div>
          <div><dt className="text-muted">Recorded by</dt><dd>{staffName(p.recordedBy)}</dd></div>
          <div className="sm:col-span-2"><dt className="text-muted">Purchase ID</dt><dd className="break-all font-mono text-xs" data-testid="purchase-id">{p.purchaseId}</dd></div>
          {p.description && <div className="sm:col-span-2"><dt className="text-muted">Description</dt><dd>{p.description}</dd></div>}
        </dl>
        {p.items.length > 0 && (
          <table className="mt-4 w-full text-left text-sm">
            <thead className="text-xs uppercase text-muted"><tr><th className="py-1">Item</th><th className="py-1">Qty</th><th className="py-1 text-right">Price</th><th className="py-1 text-right">Total</th></tr></thead>
            <tbody className="divide-y divide-gray-100">
              {p.items.map((i, n) => (
                <tr key={n}><td className="py-1">{i.name}</td><td className="py-1">{i.quantity}</td>
                  <td className="py-1 text-right">{formatMoney(i.unitPrice)}</td><td className="py-1 text-right">{formatMoney(i.lineTotal)}</td></tr>
              ))}
            </tbody>
          </table>
        )}
      </Card>
      {p.status === 'CANCELLED' && (
        <Card title="Cancellation">
          <dl className="grid grid-cols-1 gap-3 text-sm sm:grid-cols-2">
            <div><dt className="text-muted">Cancelled</dt><dd>{p.cancelledAt ? formatDateTime(p.cancelledAt) : ''}</dd></div>
            <div><dt className="text-muted">Cancelled by</dt><dd>{staffName(p.cancelledBy)}</dd></div>
            <div><dt className="text-muted">Reason</dt><dd>{reasonLabel(p.cancelReasonCode)}</dd></div>
            {p.cancelNote && <div><dt className="text-muted">Note</dt><dd>{p.cancelNote}</dd></div>}
          </dl>
        </Card>
      )}
      {p.status === 'COMPLETED' && canCancel && <CancelPurchase purchaseId={p.purchaseId} amount={p.amount} />}
      <Link className="text-sm text-brand-700 underline" to="/app/purchases">Back to purchases</Link>
    </>
  );
}

function CancelPurchase({ purchaseId, amount }: { purchaseId: string; amount: string }) {
  const queryClient = useQueryClient();
  const [reason, setReason] = useState<CancelReasonCode | ''>('');
  const [note, setNote] = useState('');
  const [confirming, setConfirming] = useState(false);
  const [problem, setProblem] = useState<string | null>(null);
  const key = useRef(crypto.randomUUID());

  const cancel = useMutation({
    mutationFn: () => api.cancelPurchase(purchaseId, key.current, {
      reasonCode: reason as CancelReasonCode, ...(note.trim() ? { note: note.trim() } : {}),
    }),
    onSuccess: (updated) => {
      queryClient.setQueryData(['purchase', purchaseId], updated);
      void queryClient.invalidateQueries({ queryKey: ['purchases'] });
    },
    onError: (e) => {
      setConfirming(false);
      setProblem(errorMessage(e));
      if (isApiError(e) && e.code === 'PURCHASE_ALREADY_CANCELLED') void queryClient.invalidateQueries({ queryKey: ['purchase', purchaseId] });
      key.current = crypto.randomUUID();
    },
  });

  const noteRequired = reason === 'OTHER';
  const noteValid = !noteRequired || (note.trim().length >= 5 && note.trim().length <= 500);

  return (
    <Card title="Cancel purchase">
      <p className="mb-4 text-sm text-muted">Cancelling keeps the purchase in the history, marked as cancelled. It cannot be undone. Partial refunds are not supported: cancel and record a new purchase instead.</p>
      {problem && <Alert>{problem}</Alert>}
      <div className="mb-4">
        <label htmlFor="reason" className="mb-1 block text-sm font-medium">Reason</label>
        <select id="reason" value={reason} onChange={(e) => { setReason(e.target.value as CancelReasonCode | ''); setConfirming(false); }}
          className="w-full rounded-md border border-gray-300 px-3 py-2 text-sm">
          <option value="">Choose a reason</option>
          {CANCEL_REASONS.map((r) => <option key={r.code} value={r.code}>{r.label}</option>)}
        </select>
      </div>
      <div className="mb-4">
        <label htmlFor="note" className="mb-1 block text-sm font-medium">Note{noteRequired ? '' : ' (optional)'}</label>
        <textarea id="note" value={note} maxLength={500} rows={2} onChange={(e) => setNote(e.target.value)}
          aria-describedby="note-help" className="w-full rounded-md border border-gray-300 px-3 py-2 text-sm" />
        <p id="note-help" className="mt-1 text-xs text-muted">{noteRequired ? 'Required for “Other”: 5 to 500 characters.' : 'Up to 500 characters.'}</p>
      </div>
      {!confirming ? (
        <Button variant="danger" disabled={!reason || !noteValid} onClick={() => setConfirming(true)}>Cancel purchase</Button>
      ) : (
        <div role="alertdialog" aria-labelledby="confirm-title" className="rounded-md border border-red-200 bg-red-50 p-4">
          <p id="confirm-title" className="mb-3 text-sm font-medium text-red-800">Cancel this {formatMoney(amount)} purchase? This cannot be undone.</p>
          <div className="flex gap-3">
            <Button variant="secondary" disabled={cancel.isPending} onClick={() => setConfirming(false)}>Keep purchase</Button>
            <Button variant="danger" disabled={cancel.isPending} onClick={() => cancel.mutate()}>
              {cancel.isPending ? 'Cancelling…' : 'Yes, cancel purchase'}
            </Button>
          </div>
        </div>
      )}
    </Card>
  );
}
