import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import { Alert, Card, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage, isApiError } from '../../lib/api/problem';
import { knownCafes } from '../../lib/cafes';
import { EngagementSummary } from '../engagement/EngagementSummary';
import { LoyaltyCard } from './LoyaltyCard';

/** Customer home: each café with its loyalty card (Phase 4) and purchases (Phase 3). Engagement summary from Phase 6. */
export function HomePage() {
  const profile = useQuery({ queryKey: ['me'], queryFn: api.me, retry: false });
  if (profile.isPending) return <Spinner />;
  if (profile.isError) {
    return isApiError(profile.error) && profile.error.code === 'CUSTOMER_PROFILE_NOT_FOUND'
      ? <Alert kind="info">You have not joined a café yet. Scan the QR code at the counter to join.</Alert>
      : <Alert>{errorMessage(profile.error)}</Alert>;
  }
  const names = new Map(knownCafes().map((c) => [c.businessId, c.name]));
  return (
    <>
      <h2 className="mb-6 text-2xl font-semibold">Hi, {profile.data.fullName.split(' ')[0]}</h2>
      <Card title="Your cafés">
        {profile.data.memberships.length === 0 ? <p className="text-sm text-muted">No memberships yet.</p> : (
          <ul className="space-y-3">
            {profile.data.memberships.map((m) => (
              <li key={m.businessId} className="rounded-md border border-gray-200 p-3">
                <p className="font-medium">{names.get(m.businessId) ?? 'Café'}</p>
                <p className="text-xs text-muted">Member since {new Date(m.joinedAt).toLocaleDateString()}</p>
                <div className="mt-3"><LoyaltyCard businessId={m.businessId} /></div>
                {m.membershipStatus === 'ACTIVE' && <EngagementSummary businessId={m.businessId} />}
                <Link className="mt-2 inline-block text-sm text-brand-700 underline" to={`/home/purchases?cafe=${m.businessId}`}>Your purchases</Link>
              </li>
            ))}
          </ul>
        )}
      </Card>
      <p className="text-center text-sm"><Link className="text-brand-700 underline" to="/home/profile">Manage your profile</Link></p>
    </>
  );
}
