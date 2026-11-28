import { Link } from 'react-router';
import { Button } from '../../components/ui';
import type { Purchase } from '../../lib/api/types';
import { formatDateTime, formatMoney, shortId } from '../../lib/format';
import { useCustomerNames, useStaffNames } from './hooks';

export function StatusBadge({ status }: { status: string }) {
  const style = status === 'CANCELLED' ? 'bg-red-50 text-red-700 border-red-200' : 'bg-green-50 text-green-800 border-green-200';
  return <span className={`inline-block rounded-full border px-2 py-0.5 text-xs font-medium ${style}`}>{status === 'CANCELLED' ? 'Cancelled' : 'Completed'}</span>;
}

/** Purchases as cards on small screens and a table from the md breakpoint (mobile-first). */
export function PurchaseList({ purchases, showCustomer = true }: { purchases: Purchase[]; showCustomer?: boolean }) {
  const names = useCustomerNames(purchases.map((p) => p.customerId));
  const staffName = useStaffNames();
  const customer = (p: Purchase) => names.get(p.customerId) ?? `Customer ${shortId(p.customerId)}`;
  return (
    <>
      <ul className="divide-y divide-gray-100 md:hidden" aria-label="Purchases">
        {purchases.map((p) => (
          <li key={p.purchaseId} className="py-3">
            <Link to={`/app/purchases/${p.purchaseId}`} className="block">
              <div className="flex items-center justify-between">
                <span className="font-semibold">{formatMoney(p.amount)}</span>
                <StatusBadge status={p.status} />
              </div>
              <p className="text-sm">{showCustomer ? customer(p) : p.description ?? `${p.items.length} item(s)`}</p>
              <p className="text-xs text-muted">{formatDateTime(p.purchasedAt)} · {staffName(p.recordedBy)}</p>
            </Link>
          </li>
        ))}
      </ul>
      <table className="hidden w-full text-left text-sm md:table">
        <thead className="text-xs uppercase text-muted">
          <tr>
            <th className="py-2">Date and time</th>
            {showCustomer && <th className="py-2">Customer</th>}
            <th className="py-2">Details</th>
            <th className="py-2 text-right">Amount</th>
            <th className="py-2">Status</th>
            <th className="py-2">Recorded by</th>
          </tr>
        </thead>
        <tbody className="divide-y divide-gray-100">
          {purchases.map((p) => (
            <tr key={p.purchaseId}>
              <td className="py-2"><Link className="text-brand-700 underline" to={`/app/purchases/${p.purchaseId}`}>{formatDateTime(p.purchasedAt)}</Link></td>
              {showCustomer && <td className="py-2"><Link className="hover:underline" to={`/app/customers/${p.customerId}`}>{customer(p)}</Link></td>}
              <td className="max-w-56 truncate py-2">{p.description ?? p.items.map((i) => i.name).join(', ')}</td>
              <td className="py-2 text-right font-medium">{formatMoney(p.amount)}</td>
              <td className="py-2"><StatusBadge status={p.status} /></td>
              <td className="py-2">{staffName(p.recordedBy)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </>
  );
}

export function Pager({ page, totalPages, totalElements, onPage }: {
  page: number; totalPages: number; totalElements: number; onPage: (page: number) => void;
}) {
  if (totalPages <= 1) return <p className="mt-3 text-xs text-muted">{totalElements} purchase(s)</p>;
  return (
    <nav className="mt-4 flex items-center justify-between text-sm" aria-label="Pages">
      <Button variant="secondary" disabled={page === 0} onClick={() => onPage(page - 1)}>Previous</Button>
      <span>Page {page + 1} of {totalPages} · {totalElements} purchases</span>
      <Button variant="secondary" disabled={page + 1 >= totalPages} onClick={() => onPage(page + 1)}>Next</Button>
    </nav>
  );
}
