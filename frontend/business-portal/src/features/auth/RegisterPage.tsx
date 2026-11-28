import { type FormEvent, useRef, useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { Alert, AuthCard, Button, Field } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import { applyTokenResponse } from '../../lib/auth/session';

type Stage = 'form' | 'creating' | 'waiting';
const POLL_INTERVAL_MS = 2000;
const POLL_LIMIT = 30;

/**
 * Owner registration (ADR-002): pending owner identity (Identity) → durable business registration (Business) →
 * poll while IN_PROGRESS → log in. The Idempotency-Key is kept for safe retries of the same submission.
 */
export function RegisterPage() {
  const navigate = useNavigate();
  const [stage, setStage] = useState<Stage>('form');
  const [error, setError] = useState<string | null>(null);
  const idempotencyKey = useRef(crypto.randomUUID());

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const ownerName = String(form.get('ownerName') ?? '').trim();
    const email = String(form.get('email') ?? '').trim();
    const password = String(form.get('password') ?? '');
    const businessName = String(form.get('businessName') ?? '').trim();
    if (password !== String(form.get('confirm') ?? '')) {
      setError('Passwords do not match.');
      return;
    }
    setError(null);
    setStage('creating');
    try {
      const { registrationTicket } = await api.startOwnerRegistration({ ownerName, email, password });
      let { data } = await api.registerBusiness(idempotencyKey.current, { registrationTicket, businessName });
      if (data.status === 'IN_PROGRESS') {
        setStage('waiting');
        for (let i = 0; i < POLL_LIMIT && data.status === 'IN_PROGRESS'; i++) {
          await new Promise((r) => setTimeout(r, POLL_INTERVAL_MS));
          data = await api.registrationStatus(data.registrationId);
        }
      }
      if (data.status === 'FAILED') {
        setError('Registration could not be completed. Please start again.');
        idempotencyKey.current = crypto.randomUUID();
        setStage('form');
        return;
      }
      if (data.status !== 'COMPLETED') {
        setError('Your café is still being set up. Try signing in in a few minutes.');
        setStage('form');
        return;
      }
      applyTokenResponse(await api.login({ email, password }));
      navigate('/app', { replace: true });
    } catch (e) {
      setError(errorMessage(e));
      idempotencyKey.current = crypto.randomUUID();
      setStage('form');
    }
  }

  const busy = stage !== 'form';
  return (
    <AuthCard title="Register your café">
      {error && <Alert>{error}</Alert>}
      {stage === 'waiting' && <Alert kind="info">Setting up your café… this can take a moment.</Alert>}
      <form onSubmit={submit} noValidate={false}>
        <Field label="Your name" name="ownerName" autoComplete="name" required maxLength={120} disabled={busy} />
        <Field label="Email" name="email" type="email" autoComplete="email" required maxLength={254} disabled={busy} />
        <Field label="Password" name="password" type="password" autoComplete="new-password" required minLength={12} maxLength={128}
          hint="At least 12 characters." disabled={busy} />
        <Field label="Confirm password" name="confirm" type="password" autoComplete="new-password" required minLength={12} disabled={busy} />
        <Field label="Café name" name="businessName" required minLength={2} maxLength={120} disabled={busy} />
        <Button type="submit" className="w-full" disabled={busy}>{busy ? 'Creating your café…' : 'Create café'}</Button>
      </form>
      <p className="mt-4 text-sm text-muted">Already registered? <Link className="text-brand-700 underline" to="/login">Sign in</Link></p>
    </AuthCard>
  );
}
