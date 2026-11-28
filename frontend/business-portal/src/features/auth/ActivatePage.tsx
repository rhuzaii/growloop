import { type FormEvent, useState } from 'react';
import { Link } from 'react-router';
import { Alert, AuthCard, Button, Field } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage, isApiError } from '../../lib/api/problem';

/** Staff account activation with the one-time code from the owner/manager (ADR-002 §4). */
export function ActivatePage() {
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState(false);
  const [busy, setBusy] = useState(false);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const password = String(form.get('password') ?? '');
    if (password !== String(form.get('confirm') ?? '')) {
      setError('Passwords do not match.');
      return;
    }
    setBusy(true);
    setError(null);
    try {
      await api.activateStaff({
        email: String(form.get('email') ?? '').trim(),
        activationCode: String(form.get('activationCode') ?? '').trim(),
        password,
      });
      setDone(true);
    } catch (e) {
      setError(isApiError(e) && e.code === 'ACTIVATION_CODE_INVALID'
        ? 'The activation code is invalid or has expired. Ask your manager for a new code.' : errorMessage(e));
    } finally {
      setBusy(false);
    }
  }

  if (done) {
    return (
      <AuthCard title="Account activated">
        <Alert kind="success">Your account is ready.</Alert>
        <Link className="text-brand-700 underline" to="/login">Sign in</Link>
      </AuthCard>
    );
  }
  return (
    <AuthCard title="Activate your staff account">
      {error && <Alert>{error}</Alert>}
      <form onSubmit={submit}>
        <Field label="Email" name="email" type="email" autoComplete="username" required />
        <Field label="Activation code" name="activationCode" required autoComplete="one-time-code" placeholder="XXXXX-XXXXX"
          pattern="[0-9A-Za-z]{5}-?[0-9A-Za-z]{5}" />
        <Field label="New password" name="password" type="password" autoComplete="new-password" required minLength={12}
          hint="At least 12 characters." />
        <Field label="Confirm password" name="confirm" type="password" autoComplete="new-password" required minLength={12} />
        <Button type="submit" className="w-full" disabled={busy}>{busy ? 'Activating…' : 'Activate account'}</Button>
      </form>
    </AuthCard>
  );
}
