import { useQuery } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { NavLink, Navigate, Outlet, useNavigate } from 'react-router';
import { Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { initSession, logout, useSession } from '../../lib/auth/session';

/** Protected customer area (customer token required). */
export function HomeLayout() {
  const session = useSession();
  const navigate = useNavigate();
  const [ready, setReady] = useState(session.status !== 'unknown');
  const unread = useQuery({ queryKey: ['notifications', 'unread'], queryFn: () => api.notifications(true), enabled: session.status === 'authenticated',
    refetchInterval: 60_000, retry: false });
  const unreadCount = unread.data?.unreadCount ?? 0;

  useEffect(() => {
    if (!ready) void initSession().finally(() => setReady(true));
  }, [ready]);

  if (!ready || session.status === 'unknown') return <Spinner label="Restoring your session…" />;
  if (session.status === 'anonymous') return <Navigate to="/login" replace />;

  const link = ({ isActive }: { isActive: boolean }) => `px-3 py-2 text-sm ${isActive ? 'font-semibold text-brand-700' : 'text-muted'}`;
  return (
    <>
      <Outlet />
      <nav aria-label="Main" className="mt-8 flex flex-wrap justify-around border-t border-gray-200 pt-3">
        <NavLink to="/home" end className={link}>Home</NavLink>
        <NavLink to="/home/loyalty" className={link}>Loyalty</NavLink>
        <NavLink to="/home/rewards" className={link}>Rewards</NavLink>
        <NavLink to="/home/progress" className={link}>Progress</NavLink>
        <NavLink to="/home/notifications" className={link} aria-label={unreadCount > 0 ? `Notifications, ${unreadCount} unread` : 'Notifications'}>
          Alerts{unreadCount > 0 && <span className="ml-1 rounded-full bg-brand-600 px-1.5 text-xs text-white">{unreadCount}</span>}
        </NavLink>
        <NavLink to="/home/purchases" className={link}>Purchases</NavLink>
        <NavLink to="/home/profile" className={link}>Profile</NavLink>
        <button type="button" className="px-3 py-2 text-sm text-muted" onClick={() => void logout().then(() => navigate('/login', { replace: true }))}>
          Sign out
        </button>
      </nav>
    </>
  );
}
