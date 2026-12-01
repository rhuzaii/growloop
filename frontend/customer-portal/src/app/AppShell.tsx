import { Outlet } from 'react-router';
import { ReauthHost } from '../components/ReauthHost';

/** Technical application shell. Product navigation and screens arrive with their phases. */
export function AppShell() {
  return (
    <div className="mx-auto flex min-h-dvh w-full max-w-md flex-col px-4 py-6">
      <header className="mb-6 border-b border-brand-100 pb-4">
        <h1 className="text-2xl font-semibold text-brand-700">GrowLoop</h1>
      </header>
      <main className="flex-1">
        <Outlet />
        <ReauthHost />
      </main>
    </div>
  );
}
