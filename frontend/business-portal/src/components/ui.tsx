import type { ButtonHTMLAttributes, InputHTMLAttributes, ReactNode } from 'react';
import { useId } from 'react';

export function Button({ variant = 'primary', className = '', ...props }: ButtonHTMLAttributes<HTMLButtonElement> & {
  variant?: 'primary' | 'secondary' | 'danger';
}) {
  const styles = {
    primary: 'bg-brand-600 text-white hover:bg-brand-700 disabled:bg-brand-500/50',
    secondary: 'border border-gray-300 bg-white text-ink hover:bg-gray-50 disabled:opacity-50',
    danger: 'border border-red-300 bg-white text-red-700 hover:bg-red-50 disabled:opacity-50',
  }[variant];
  return <button className={`rounded-md px-4 py-2 text-sm font-medium ${styles} ${className}`} {...props} />;
}

export function Field({ label, hint, error, ...props }: InputHTMLAttributes<HTMLInputElement> & {
  label: string;
  hint?: string;
  error?: string | undefined;
}) {
  const id = useId();
  return (
    <div className="mb-4">
      <label htmlFor={id} className="mb-1 block text-sm font-medium">{label}</label>
      <input id={id} className="w-full rounded-md border border-gray-300 px-3 py-2 text-sm" aria-invalid={error ? true : undefined}
        aria-describedby={hint || error ? `${id}-help` : undefined} {...props} />
      {(hint || error) && (
        <p id={`${id}-help`} className={`mt-1 text-xs ${error ? 'text-red-700' : 'text-muted'}`}>{error ?? hint}</p>
      )}
    </div>
  );
}

export function Alert({ kind = 'error', children }: { kind?: 'error' | 'info' | 'success'; children: ReactNode }) {
  const styles = { error: 'border-red-200 bg-red-50 text-red-800', info: 'border-brand-100 bg-brand-50 text-ink',
    success: 'border-green-200 bg-green-50 text-green-800' }[kind];
  return <div role={kind === 'error' ? 'alert' : 'status'} className={`mb-4 rounded-md border px-3 py-2 text-sm ${styles}`}>{children}</div>;
}

export function Spinner({ label = 'Loading…' }: { label?: string }) {
  return <p role="status" className="text-sm text-muted">{label}</p>;
}

export function Card({ title, children, actions }: { title: string; children: ReactNode; actions?: ReactNode }) {
  return (
    <section className="mb-6 rounded-lg border border-gray-200 bg-white p-5 shadow-sm" aria-label={title}>
      <div className="mb-4 flex items-center justify-between gap-4">
        <h2 className="text-lg font-semibold">{title}</h2>
        {actions}
      </div>
      {children}
    </section>
  );
}

export function AuthCard({ title, children }: { title: string; children: ReactNode }) {
  return (
    <div className="mx-auto mt-12 w-full max-w-md rounded-lg border border-gray-200 bg-white p-6 shadow-sm">
      <p className="mb-1 text-sm font-semibold text-brand-700">GrowLoop Business</p>
      <h1 className="mb-6 text-2xl font-semibold">{title}</h1>
      {children}
    </div>
  );
}
