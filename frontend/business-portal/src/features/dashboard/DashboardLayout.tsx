import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { NavLink, Navigate, Outlet, useNavigate } from 'react-router';
import { Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { initSession, logout, useSession } from '../../lib/auth/session';

/** Protected area: restores the session, requires a business-scoped staff token and shows role-aware navigation. */
export function DashboardLayout() {
  const session = useSession();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [ready, setReady] = useState(session.status !== 'unknown');

  useEffect(() => {
    if (!ready) void initSession().finally(() => setReady(true));
  }, [ready]);

  const business = useQuery({
    queryKey: ['business', session.activeBusinessId],
    queryFn: async () => (await api.myBusiness()).data,
    enabled: session.status === 'authenticated' && !!session.activeBusinessId,
  });

  if (!ready || session.status === 'unknown') return <div className="p-8"><Spinner label="Restoring your session…" /></div>;
  if (session.status === 'anonymous') return <Navigate to="/login" replace />;
  if (session.requiresBusinessSelection || !session.activeBusinessId) return <Navigate to="/select-business" replace />;

  const canManage = session.role === 'OWNER' || session.role === 'MANAGER';
  const link = ({ isActive }: { isActive: boolean }) =>
    `block rounded-md px-3 py-2 text-sm ${isActive ? 'bg-brand-100 font-medium text-brand-700' : 'hover:bg-gray-100'}`;

  async function signOut() {
    await logout();
    queryClient.clear();
    navigate('/login', { replace: true });
  }

  return (
    <div className="min-h-dvh bg-gray-50">
      <header className="border-b border-gray-200 bg-white">
        <div className="mx-auto flex max-w-6xl items-center justify-between px-6 py-3">
          <div>
            <p className="text-xs font-semibold uppercase tracking-wide text-brand-700">GrowLoop Business</p>
            <h1 className="text-lg font-semibold">{business.data?.name ?? 'Your café'}</h1>
          </div>
          <div className="flex items-center gap-3 text-sm">
            <span className="rounded-full bg-gray-100 px-2 py-1 text-xs" aria-label="Your role">{session.role}</span>
            {session.memberships.length > 1 && (
              <NavLink to="/select-business" className="text-brand-700 underline">Switch café</NavLink>
            )}
            <button type="button" onClick={() => void signOut()} className="text-brand-700 underline">Sign out</button>
          </div>
        </div>
      </header>
      <div className="mx-auto grid max-w-6xl gap-6 px-6 py-6 md:grid-cols-[200px_1fr]">
        <nav aria-label="Main" className="flex gap-1 overflow-x-auto md:block">
          <NavLink to="/app" end className={link}>Overview</NavLink>
          <NavLink to="/app/purchases" className={link}>Purchases</NavLink>
          <NavLink to="/app/customers" className={link}>Customers</NavLink>
          <NavLink to="/app/redeem" className={link}>Redeem</NavLink>
          {canManage && <NavLink to="/app/loyalty" className={link}>Loyalty</NavLink>}
          {canManage && <NavLink to="/app/rewards" className={link}>Rewards</NavLink>}
          {canManage && <NavLink to="/app/engagement" className={link}>Engagement</NavLink>}
          {canManage && <NavLink to="/app/staff" className={link}>Staff</NavLink>}
          {canManage && <NavLink to="/app/settings" className={link}>Settings</NavLink>}
        </nav>
        <main><Outlet /></main>
      </div>
    </div>
  );
}
