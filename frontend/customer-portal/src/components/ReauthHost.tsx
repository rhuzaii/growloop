import { useQueryClient } from '@tanstack/react-query';
import { type KeyboardEvent, useEffect, useId, useRef, useState } from 'react';
import { api } from '../lib/api/endpoints';
import { setReauthPrompt } from '../lib/auth/reauth';
import { PhoneOtp } from './PhoneOtp';

const FOCUSABLE = 'button:not([disabled]), input:not([disabled]), a[href], [tabindex]:not([tabindex="-1"])';

/**
 * Shows the "sign in again" step when the API asks for a recent sign-in (403 REAUTHENTICATION_REQUIRED, ADR-012).
 * The code goes to the signed-in customer's own number, so the customer cannot switch to another account here.
 * Mounted once in the app shell; the API client waits for it and then retries the original request.
 */
export function ReauthHost() {
  const queryClient = useQueryClient();
  const [open, setOpen] = useState<{ mobile: string; resolve: (ok: boolean) => void } | null>(null);
  const current = useRef<((ok: boolean) => void) | null>(null);

  useEffect(() => {
    setReauthPrompt(async () => {
      let mobile: string;
      try {
        mobile = (await queryClient.fetchQuery({ queryKey: ['me'], queryFn: api.me, staleTime: 60_000 })).mobileNumber;
      } catch {
        return false;
      }
      return new Promise<boolean>((resolve) => {
        current.current = resolve;
        setOpen({ mobile, resolve });
      });
    });
    return () => {
      setReauthPrompt(null);
      current.current?.(false); // the page is going away: release whoever is waiting for the dialog
      current.current = null;
    };
  }, [queryClient]);

  if (!open) return null;
  const finish = (ok: boolean) => {
    current.current = null;
    open.resolve(ok);
    setOpen(null);
  };
  return <ReauthDialog mobile={open.mobile} onDone={finish} />;
}

function ReauthDialog({ mobile, onDone }: { mobile: string; onDone: (ok: boolean) => void }) {
  const titleId = useId();
  const dialog = useRef<HTMLDivElement>(null);

  useEffect(() => {
    // Keyboard users land inside the dialog and return to where they were when it closes.
    const previous = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    dialog.current?.querySelector<HTMLElement>(FOCUSABLE)?.focus();
    return () => previous?.focus();
  }, []);

  function onKeyDown(event: KeyboardEvent<HTMLDivElement>) {
    if (event.key === 'Escape') {
      onDone(false);
      return;
    }
    if (event.key !== 'Tab') return;
    const items = Array.from(dialog.current?.querySelectorAll<HTMLElement>(FOCUSABLE) ?? []);
    const first = items[0];
    const last = items[items.length - 1];
    if (!first || !last) return;
    if (event.shiftKey && document.activeElement === first) {
      event.preventDefault();
      last.focus();
    } else if (!event.shiftKey && document.activeElement === last) {
      event.preventDefault();
      first.focus();
    }
  }

  return (
    <div className="fixed inset-0 z-50 flex items-end justify-center bg-black/40 p-4 sm:items-center">
      <div ref={dialog} role="dialog" aria-modal="true" aria-labelledby={titleId} onKeyDown={onKeyDown}
        className="w-full max-w-md rounded-lg bg-white p-5 shadow-lg">
        <h2 id={titleId} className="mb-1 text-lg font-semibold">Confirm it is you</h2>
        <p className="mb-4 text-sm text-muted">For your security, sign in again with a new code to continue.</p>
        <PhoneOtp mobile={mobile} onVerified={() => onDone(true)} />
        <button type="button" className="mt-3 w-full text-sm text-brand-700 underline" onClick={() => onDone(false)}>Cancel</button>
      </div>
    </div>
  );
}
