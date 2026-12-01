import { useQueryClient } from '@tanstack/react-query';
import { useEffect, useRef } from 'react';
import { useLocation } from 'react-router';
import { forgetCafes } from '../../lib/cafes';
import { logout } from '../../lib/auth/session';

/**
 * Final screen after a deletion request. It needs no sign-in. The sign-out happens here, once this page is showing: signing
 * out earlier, while the signed-in area is still on screen, would send the customer to the sign-in page instead.
 */
export function AccountDeletedPage() {
  const state = useLocation().state as { erasureRequestId?: string } | null;
  const queryClient = useQueryClient();
  const heading = useRef<HTMLHeadingElement>(null);

  useEffect(() => {
    heading.current?.focus();
    queryClient.clear();
    forgetCafes();
    void logout();
  }, [queryClient]);

  return (
    <section aria-labelledby="deleted-title">
      <h2 id="deleted-title" ref={heading} tabIndex={-1} className="mb-3 text-2xl font-semibold outline-none">We received your request</h2>
      <p className="mb-3 text-sm">You have been signed out. Your name, contact details and choices are being removed, and sign-in with this number will stop working.</p>
      <p className="mb-3 text-sm">There is nothing more you need to do. You can close this page.</p>
      {state?.erasureRequestId && (
        <p className="text-sm text-muted">Reference: <span className="font-mono">{state.erasureRequestId}</span></p>
      )}
    </section>
  );
}
