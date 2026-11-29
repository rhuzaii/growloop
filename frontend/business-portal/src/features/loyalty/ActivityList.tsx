import { Link } from 'react-router';
import type { LedgerEntry } from '../../lib/api/types';
import { formatDateTime, shortId } from '../../lib/format';
import { useCustomerNames } from '../purchases/hooks';
import { entryLabel, signed } from './loyaltyFormat';

/** Ledger entries with customer names; reversals and negative adjustments shown in red. */
export function ActivityList({ entries, showCustomer = true }: { entries: LedgerEntry[]; showCustomer?: boolean }) {
  const names = useCustomerNames(showCustomer ? entries.map((e) => e.customerId) : []);
  return (
    <ul className="divide-y divide-gray-100" aria-label="Loyalty activity">
      {entries.map((e) => (
        <li key={e.entryId} className="flex items-start justify-between gap-3 py-2 text-sm">
          <div>
            <p className="font-medium">{entryLabel(e)}</p>
            <p className="text-xs text-muted">
              {formatDateTime(e.createdAt)}
              {showCustomer && <> · <Link className="hover:underline" to={`/app/customers/${e.customerId}`}>{names.get(e.customerId) ?? `Customer ${shortId(e.customerId)}`}</Link></>}
              {e.sourceType === 'PURCHASE' && <> · <Link className="hover:underline" to={`/app/purchases/${e.sourceId}`}>purchase</Link></>}
              {e.reason && <> · {e.reason}</>}
            </p>
          </div>
          <div className="text-right">
            <p className={`font-semibold ${e.delta < 0 ? 'text-red-700' : 'text-green-800'}`}>{signed(e.delta)}</p>
            <p className="text-xs text-muted">balance {e.balanceAfter}</p>
          </div>
        </li>
      ))}
    </ul>
  );
}
