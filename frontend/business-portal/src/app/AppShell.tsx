import { Outlet } from 'react-router';

/** Layout of the public pages (sign-in, registration, activation). */
export function AppShell() {
  return (
    <div className="min-h-dvh bg-gray-50 px-4 py-6">
      <h1 className="sr-only">GrowLoop Business Portal</h1>
      <Outlet />
    </div>
  );
}
