import { Outlet } from 'react-router';

/** Technical application shell. Product navigation and screens arrive with their phases. */
export function AppShell() {
  return (
    <div className="mx-auto flex min-h-dvh w-full max-w-6xl flex-col px-6 py-8">
      <header className="mb-6 border-b border-brand-100 pb-4">
        <h1 className="text-2xl font-semibold text-brand-700">GrowLoop Business Portal</h1>
      </header>
      <main className="flex-1">
        <Outlet />
      </main>
    </div>
  );
}
