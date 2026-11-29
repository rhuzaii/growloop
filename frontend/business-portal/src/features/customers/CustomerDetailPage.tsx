import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useParams } from 'react-router';
import { Alert, Button, Card, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage, isApiError } from '../../lib/api/problem';
import { formatDateTime } from '../../lib/format';
import { CustomerLoyaltyCard } from '../loyalty/CustomerLoyaltyCard';
import { Pager, PurchaseList } from '../purchases/shared';

/** A customer of this café (full or limited view, decided by the server) and their purchase history. */
export function CustomerDetailPage() {
  const { customerId = '' } = useParams();
  const [page, setPage] = useState(0);
  const customer = useQuery({ queryKey: ['customer', customerId], queryFn: () => api.customer(customerId) });
  const purchases = useQuery({
    queryKey: ['purchases', { customerId, page }],
    queryFn: () => api.purchases({ customerId, page, size: 10 }),
    enabled: customer.isSuccess,
  });

  if (customer.isPending) return <Spinner label="Loading customer…" />;
  if (customer.isError) {
    const notFound = isApiError(customer.error) && (customer.error.status === 404 || customer.error.status === 400);
    return (
      <Card title="Customer">
        <Alert>{notFound ? 'This customer is not a member of this café.' : errorMessage(customer.error)}</Alert>
        <Link className="text-brand-700 underline" to="/app/customers">Back to customers</Link>
      </Card>
    );
  }
  const c = customer.data;
  return (
    <>
      <Card title={c.fullName} actions={<Link to={`/app/purchases/new?customerId=${c.customerId}`}><Button>Record purchase</Button></Link>}>
        <dl className="grid grid-cols-1 gap-3 text-sm sm:grid-cols-2">
          <div><dt className="text-muted">Mobile number</dt><dd className="font-mono">{c.view === 'FULL' ? c.mobileNumber : c.mobileNumberMasked}</dd></div>
          <div><dt className="text-muted">Joined this café</dt><dd>{formatDateTime(c.registeredAt)}</dd></div>
          {c.view === 'FULL' && (
            <>
              <div><dt className="text-muted">Email</dt><dd>{c.email ?? '—'}</dd></div>
              <div><dt className="text-muted">Membership</dt><dd>{c.membershipStatus}</dd></div>
              <div><dt className="text-muted">Marketing messages</dt><dd>{c.marketingConsent ? 'Agreed' : 'Not agreed'}</dd></div>
            </>
          )}
        </dl>
      </Card>
      <CustomerLoyaltyCard customerId={c.customerId} />
      <Card title="Purchase history">
        {purchases.isPending && <Spinner label="Loading purchases…" />}
        {purchases.isError && <Alert>{errorMessage(purchases.error)}</Alert>}
        {purchases.data && purchases.data.items.length === 0 && <p className="py-4 text-sm text-muted">No purchases yet.</p>}
        {purchases.data && purchases.data.items.length > 0 && (
          <>
            <PurchaseList purchases={purchases.data.items} showCustomer={false} />
            <Pager page={purchases.data.page} totalPages={purchases.data.totalPages} totalElements={purchases.data.totalElements} onPage={setPage} />
          </>
        )}
      </Card>
    </>
  );
}
