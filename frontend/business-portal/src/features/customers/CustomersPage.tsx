import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { Alert, Button, Card, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import { useSession } from '../../lib/auth/session';
import { formatDateTime } from '../../lib/format';
import { CustomerPicker } from './CustomerPicker';
import { customerPhone } from './customerFormat';

/** Customers of this café. OWNER/MANAGER can browse the list; STAFF search only (ADR-011 §3). */
export function CustomersPage() {
  const session = useSession();
  const navigate = useNavigate();
  const canBrowse = session.role === 'OWNER' || session.role === 'MANAGER';
  const [page, setPage] = useState(0);
  const list = useQuery({
    queryKey: ['customers', page],
    queryFn: () => api.searchCustomers({ page, size: 20 }),
    enabled: canBrowse,
  });

  return (
    <>
      <Card title="Find a customer">
        <CustomerPicker label="Search customers" onSelect={(c) => void navigate(`/app/customers/${c.customerId}`)} />
      </Card>
      {canBrowse && (
        <Card title="All customers">
          {list.isPending && <Spinner label="Loading customers…" />}
          {list.isError && <Alert>{errorMessage(list.error)}</Alert>}
          {list.data && list.data.items.length === 0 && (
            <p className="py-6 text-center text-sm text-muted">No customers yet. Share your QR join link from the Overview page.</p>
          )}
          {list.data && list.data.items.length > 0 && (
            <>
              <ul className="divide-y divide-gray-100" aria-label="Customers">
                {list.data.items.map((c) => (
                  <li key={c.customerId} className="flex items-center justify-between py-2 text-sm">
                    <Link className="font-medium text-brand-700 underline" to={`/app/customers/${c.customerId}`}>{c.fullName}</Link>
                    <span className="text-xs text-muted">{customerPhone(c)} · joined {formatDateTime(c.registeredAt)}</span>
                  </li>
                ))}
              </ul>
              {list.data.totalPages > 1 && (
                <nav className="mt-4 flex items-center justify-between text-sm" aria-label="Pages">
                  <Button variant="secondary" disabled={page === 0} onClick={() => setPage(page - 1)}>Previous</Button>
                  <span>Page {page + 1} of {list.data.totalPages}</span>
                  <Button variant="secondary" disabled={page + 1 >= list.data.totalPages} onClick={() => setPage(page + 1)}>Next</Button>
                </nav>
              )}
            </>
          )}
        </Card>
      )}
    </>
  );
}
