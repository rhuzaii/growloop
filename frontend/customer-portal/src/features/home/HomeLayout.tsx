import { useEffect, useState } from 'react';
import { NavLink, Navigate, Outlet, useNavigate } from 'react-router';
import { Spinner } from '../../components/ui';
import { initSession, logout, useSession } from '../../lib/auth/session';

/** Protected customer area (customer token required). */
export function HomeLayout() {
  const session = useSession();
  const navigate = useNavigate();
  const [ready, setReady] = useState(session.status !== 'unknown');

  useEffect(() => {
    if (!ready) void initSession().finally(() => setReady(true));
  }, [ready]);

  if (!ready || session.status === 'unknown') return <Spinner label="Restoring your session…" />;
  if (session.status === 'anonymous') return <Navigate to="/login" replace />;

  const link = ({ isActive }: { isActive: boolean }) => `px-3 py-2 text-sm ${isActive ? 'font-semibold text-brand-700' : 'text-muted'}`;
  return (
    <>
      <Outlet />
      <nav aria-label="Main" className="mt-8 flex justify-around border-t border-gray-200 pt-3">
        <NavLink to="/home" end className={link}>Home</NavLink>
        <NavLink to="/home/loyalty" className={link}>Loyalty</NavLink>
        <NavLink to="/home/purchases" className={link}>Purchases</NavLink>
        <NavLink to="/home/profile" className={link}>Profile</NavLink>
        <button type="button" className="px-3 py-2 text-sm text-muted" onClick={() => void logout().then(() => navigate('/login', { replace: true }))}>
          Sign out
        </button>
      </nav>
    </>
  );
}
