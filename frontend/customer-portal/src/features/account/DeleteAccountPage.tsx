import { useMutation } from '@tanstack/react-query';
import { type FormEvent, useEffect, useRef, useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { Alert, Button, Field } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';

export const CONFIRMATION_WORD = 'DELETE';

/**
 * Account deletion (ADR-012). Irreversible, so the customer reads what happens and types DELETE. If the API asks for a
 * recent sign-in, the API client shows the code step and retries once. After the request the customer is signed out and
 * sees a confirmation that needs no sign-in.
 */
export function DeleteAccountPage() {
  const navigate = useNavigate();
  const [typed, setTyped] = useState('');
  const heading = useRef<HTMLHeadingElement>(null);
  const failure = useRef<HTMLDivElement>(null);

  const erase = useMutation({
    mutationFn: api.requestErasure,
    onSuccess: (request) => {
      // The final page signs the customer out once it is showing (see AccountDeletedPage).
      navigate('/account-deleted', { replace: true, state: { erasureRequestId: request.erasureRequestId } });
    },
  });

  useEffect(() => heading.current?.focus(), []);
  useEffect(() => {
    if (erase.isError) failure.current?.focus();
  }, [erase.isError]);

  const confirmed = typed.trim() === CONFIRMATION_WORD;

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (confirmed && !erase.isPending) erase.mutate();
  }

  return (
    <section aria-labelledby="delete-title">
      <h2 id="delete-title" ref={heading} tabIndex={-1} className="mb-4 text-2xl font-semibold outline-none">Delete your account</h2>
      <div className="mb-6 rounded-lg border border-red-200 bg-red-50 p-4 text-sm text-red-900">
        <p className="font-semibold">This cannot be undone.</p>
        <p className="mt-1">Once you confirm, we cannot bring your account back.</p>
      </div>

      <h3 className="mb-2 font-semibold">What we delete</h3>
      <ul className="mb-4 list-disc space-y-1 pl-5 text-sm">
        <li>Your name, mobile number, email address and date of birth.</li>
        <li>Your offer and news choice, and your reward alerts.</li>
        <li>Any reward code you have not used yet. It is cancelled and your points or stamps are released.</li>
        <li>Your sign-in. <strong>You will not be able to sign in with this number to this account again.</strong></li>
      </ul>

      <h3 className="mb-2 font-semibold">What we keep</h3>
      <p className="mb-4 text-sm">
        The cafés you visited keep their purchase, stamp or points and reward records, because they need them for their own accounts
        and so balances stay correct. Your name and contact details are removed from them, so these records no longer say who you are.
        If you join a café again later with the same number, you start fresh with no points or rewards.
      </p>

      <h3 className="mb-2 font-semibold">What happens next</h3>
      <p className="mb-6 text-sm">We sign you out straight away. Finishing the clean-up in all our systems can take a little while.</p>

      {erase.isError && (
        <div ref={failure} tabIndex={-1} className="outline-none">
          <Alert>{errorMessage(erase.error, 'We could not delete your account. Please try again.')}</Alert>
        </div>
      )}

      <form onSubmit={submit} noValidate>
        <Field label={`Type ${CONFIRMATION_WORD} to confirm`} name="confirmation" value={typed} onChange={(e) => setTyped(e.target.value)}
          autoComplete="off" autoCapitalize="characters" spellCheck={false} hint="Use capital letters." />
        <div className="flex flex-col gap-3">
          <Button type="submit" variant="danger" className="w-full" disabled={!confirmed || erase.isPending}>
            {erase.isPending ? 'Deleting…' : 'Delete my account'}
          </Button>
          <Link to="/home/profile" className="rounded-md border border-gray-300 px-4 py-2 text-center text-sm font-medium text-ink hover:bg-gray-50">
            Keep my account
          </Link>
        </div>
      </form>
    </section>
  );
}
