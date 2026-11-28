import { useQuery } from '@tanstack/react-query';
import { type FormEvent, useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { Alert, Button, Card, Spinner } from '../../components/ui';
import { api, type PurchaseFilters } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import type { BusinessCustomer, PurchaseStatus } from '../../lib/api/types';
import { useSession } from '../../lib/auth/session';
import { endOfDayIst, startOfDayIst } from '../../lib/format';
import { CustomerPicker } from '../customers/CustomerPicker';
import { Pager, PurchaseList } from './shared';

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * Purchase history of the active café. OWNER/MANAGER see everything; STAFF see today's purchases, or one customer's
 * history (ADR-011 §3). The server applies the same limits whatever this page sends.
 */
export function PurchasesPage() {
  const session = useSession();
  const navigate = useNavigate();
  const isStaff = session.role === 'STAFF';
  const [status, setStatus] = useState<PurchaseStatus | ''>('');
  const [fromDate, setFromDate] = useState('');
  const [toDate, setToDate] = useState('');
  const [customer, setCustomer] = useState<BusinessCustomer | null>(null);
  const [sort, setSort] = useState<NonNullable<PurchaseFilters['sort']>>('purchasedAt,desc');
  const [page, setPage] = useState(0);
  const [lookup, setLookup] = useState('');
  const [lookupError, setLookupError] = useState<string | null>(null);

  const filters: PurchaseFilters = {
    customerId: customer?.customerId,
    status: status || undefined,
    from: fromDate ? startOfDayIst(fromDate) : undefined,
    to: toDate ? endOfDayIst(toDate) : undefined,
    sort, page, size: 20,
  };
  const purchases = useQuery({ queryKey: ['purchases', filters], queryFn: () => api.purchases(filters) });

  function change<T>(set: (value: T) => void) {
    return (value: T) => {
      set(value);
      setPage(0);
    };
  }

  function findById(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const id = lookup.trim();
    if (!UUID.test(id)) {
      setLookupError('Enter a full purchase ID (for example 9d8c7b6a-5f4e-4d3c-8b2a-190817263544).');
      return;
    }
    setLookupError(null);
    void navigate(`/app/purchases/${id}`);
  }

  return (
    <>
      <Card title="Purchases" actions={<Link to="/app/purchases/new"><Button>Record purchase</Button></Link>}>
        {isStaff && !customer && (
          <Alert kind="info">You are seeing today's purchases. To see older purchases, choose a customer.</Alert>
        )}
        <form onSubmit={findById} className="mb-4 flex flex-col gap-2 sm:flex-row sm:items-end">
          <div className="flex-1">
            <label htmlFor="purchase-id" className="mb-1 block text-sm font-medium">Find a purchase by ID</label>
            <input id="purchase-id" value={lookup} onChange={(e) => setLookup(e.target.value)} placeholder="Purchase ID"
              className="w-full rounded-md border border-gray-300 px-3 py-2 font-mono text-sm" />
          </div>
          <Button type="submit" variant="secondary">Open</Button>
        </form>
        {lookupError && <Alert>{lookupError}</Alert>}

        <div className="grid gap-x-4 sm:grid-cols-2 lg:grid-cols-4">
          <div className="mb-4">
            <label htmlFor="status" className="mb-1 block text-sm font-medium">Status</label>
            <select id="status" value={status} onChange={(e) => change(setStatus)(e.target.value as PurchaseStatus | '')}
              className="w-full rounded-md border border-gray-300 px-3 py-2 text-sm">
              <option value="">All</option>
              <option value="COMPLETED">Completed</option>
              <option value="CANCELLED">Cancelled</option>
            </select>
          </div>
          {(!isStaff || customer) && (
            <>
              <div className="mb-4">
                <label htmlFor="from" className="mb-1 block text-sm font-medium">From date</label>
                <input id="from" type="date" value={fromDate} onChange={(e) => change(setFromDate)(e.target.value)}
                  className="w-full rounded-md border border-gray-300 px-3 py-2 text-sm" />
              </div>
              <div className="mb-4">
                <label htmlFor="to" className="mb-1 block text-sm font-medium">To date</label>
                <input id="to" type="date" value={toDate} min={fromDate || undefined} onChange={(e) => change(setToDate)(e.target.value)}
                  className="w-full rounded-md border border-gray-300 px-3 py-2 text-sm" />
              </div>
            </>
          )}
          <div className="mb-4">
            <label htmlFor="sort" className="mb-1 block text-sm font-medium">Sort by</label>
            <select id="sort" value={sort} onChange={(e) => change(setSort)(e.target.value as NonNullable<PurchaseFilters['sort']>)}
              className="w-full rounded-md border border-gray-300 px-3 py-2 text-sm">
              <option value="purchasedAt,desc">Newest first</option>
              <option value="purchasedAt,asc">Oldest first</option>
              <option value="amount,desc">Highest amount</option>
              <option value="amount,asc">Lowest amount</option>
            </select>
          </div>
        </div>
        {customer ? (
          <p className="mb-4 text-sm">
            Customer: <strong>{customer.fullName}</strong>{' '}
            <button type="button" className="text-brand-700 underline" onClick={() => change(setCustomer)(null)}>Clear</button>
          </p>
        ) : (
          <CustomerPicker label="Filter by customer" onSelect={change(setCustomer)} />
        )}

        {purchases.isPending && <Spinner label="Loading purchases…" />}
        {purchases.isError && <Alert>{errorMessage(purchases.error)}</Alert>}
        {purchases.data && purchases.data.items.length === 0 && (
          <p className="py-6 text-center text-sm text-muted">No purchases match these filters.</p>
        )}
        {purchases.data && purchases.data.items.length > 0 && (
          <>
            <PurchaseList purchases={purchases.data.items} />
            <Pager page={purchases.data.page} totalPages={purchases.data.totalPages} totalElements={purchases.data.totalElements} onPage={setPage} />
          </>
        )}
      </Card>
    </>
  );
}
