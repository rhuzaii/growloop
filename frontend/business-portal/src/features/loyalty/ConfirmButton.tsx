import { type ReactNode, useState } from 'react';
import { Button } from '../../components/ui';

/** A button that asks for confirmation before a sensitive action. */
export function ConfirmButton({ label, question, confirmLabel, onConfirm, pending, variant = 'secondary', children }: {
  label: string; question: string; confirmLabel: string; onConfirm: () => void; pending?: boolean;
  variant?: 'primary' | 'secondary' | 'danger'; children?: ReactNode;
}) {
  const [open, setOpen] = useState(false);
  if (!open) return <Button variant={variant} onClick={() => setOpen(true)}>{label}</Button>;
  return (
    <div role="alertdialog" aria-label={label} className="rounded-md border border-amber-200 bg-amber-50 p-3 text-sm">
      <p className="mb-2 font-medium">{question}</p>
      {children}
      <div className="flex gap-2">
        <Button variant="secondary" disabled={pending} onClick={() => setOpen(false)}>Cancel</Button>
        <Button variant={variant === 'danger' ? 'danger' : 'primary'} disabled={pending} onClick={onConfirm}>{pending ? 'Working…' : confirmLabel}</Button>
      </div>
    </div>
  );
}
