import { useState } from 'react';
import { Navigate, useNavigate } from 'react-router';
import { Alert, AuthCard, Button } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import { applyTokenResponse, useSession } from '../../lib/auth/session';

/** Active-business selection for staff with several memberships (ADR-004). The server checks every choice. */
export function SelectBusinessPage() {
  const session = useSession();
  const navigate = useNavigate();
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState<string | null>(null);

  if (session.status !== 'authenticated') return <Navigate to="/login" replace />;

  async function choose(businessId: string) {
    setPending(businessId);
    setError(null);
    try {
      applyTokenResponse(await api.selectBusiness(businessId));
      navigate('/app', { replace: true });
    } catch (e) {
      setError(errorMessage(e));
    } finally {
      setPending(null);
    }
  }

  return (
    <AuthCard title="Choose a café">
      {error && <Alert>{error}</Alert>}
      {session.memberships.length === 0 ? <Alert kind="info">You have no active café memberships.</Alert> : (
        <ul className="space-y-2">
          {session.memberships.map((m) => (
            <li key={m.businessId} className="flex items-center justify-between rounded-md border border-gray-200 p-3">
              <div>
                <p className="font-medium">{m.businessLabel}</p>
                <p className="text-xs text-muted">{m.role}</p>
              </div>
              <Button onClick={() => void choose(m.businessId)} disabled={pending !== null}
                aria-label={`Open ${m.businessLabel}`}>{pending === m.businessId ? 'Opening…' : 'Open'}</Button>
            </li>
          ))}
        </ul>
      )}
    </AuthCard>
  );
}
