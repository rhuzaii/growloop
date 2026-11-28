import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { QrCode } from '../../components/QrCode';
import { Alert, Button, Card, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';

/** Dashboard shell: café profile and the QR join link. Analytics arrive in later phases. */
export function OverviewPage() {
  const business = useQuery({ queryKey: ['business'], queryFn: async () => (await api.myBusiness()).data });
  const link = useQuery({ queryKey: ['join-link'], queryFn: api.joinLink });
  const [copied, setCopied] = useState(false);

  return (
    <>
      <Card title="Café">
        {business.isPending && <Spinner />}
        {business.isError && <Alert>{errorMessage(business.error)}</Alert>}
        {business.data && (
          <dl className="grid grid-cols-1 gap-3 text-sm sm:grid-cols-2">
            <div><dt className="text-muted">Name</dt><dd className="font-medium">{business.data.name}</dd></div>
            <div><dt className="text-muted">Business code</dt><dd className="font-medium">{business.data.businessCode}</dd></div>
            <div><dt className="text-muted">Status</dt><dd className="font-medium">{business.data.status}</dd></div>
            <div><dt className="text-muted">Join link name</dt><dd className="font-medium">{business.data.joinSlug}</dd></div>
          </dl>
        )}
      </Card>
      <Card title="Customer join link">
        {link.isPending && <Spinner />}
        {link.isError && <Alert>{errorMessage(link.error)}</Alert>}
        {link.data && (
          <div className="flex flex-col gap-6 sm:flex-row sm:items-start">
            <QrCode value={link.data.joinUrl} label="QR code for the customer join link" />
            <div className="text-sm">
              <p className="mb-2 text-muted">Customers scan this code to join your loyalty programme. It contains only this public link.</p>
              <p className="mb-3 break-all font-mono" data-testid="join-url">{link.data.joinUrl}</p>
              <Button variant="secondary" onClick={() => void navigator.clipboard.writeText(link.data.joinUrl).then(() => setCopied(true))}>
                {copied ? 'Copied' : 'Copy link'}
              </Button>
            </div>
          </div>
        )}
      </Card>
    </>
  );
}
