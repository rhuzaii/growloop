import { type FormEvent, useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { Alert, AuthCard, Button, Field } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage, isApiError } from '../../lib/api/problem';
import { applyTokenResponse } from '../../lib/auth/session';

export function LoginPage() {
  const navigate = useNavigate();
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    setBusy(true);
    setError(null);
    try {
      const token = await api.login({ email: String(form.get('email') ?? '').trim(), password: String(form.get('password') ?? '') });
      applyTokenResponse(token);
      navigate(token.requiresBusinessSelection ? '/select-business' : '/app', { replace: true });
    } catch (e) {
      setError(isApiError(e) && e.code === 'REGISTRATION_INCOMPLETE'
        ? 'Your café registration has not completed yet. Please try again shortly.'
        : isApiError(e) && e.status === 401 ? 'The email or password is incorrect.' : errorMessage(e));
    } finally {
      setBusy(false);
    }
  }

  return (
    <AuthCard title="Sign in">
      {error && <Alert>{error}</Alert>}
      <form onSubmit={submit}>
        <Field label="Email" name="email" type="email" autoComplete="username" required />
        <Field label="Password" name="password" type="password" autoComplete="current-password" required />
        <Button type="submit" className="w-full" disabled={busy}>{busy ? 'Signing in…' : 'Sign in'}</Button>
      </form>
      <div className="mt-4 space-y-1 text-sm text-muted">
        <p>New café? <Link className="text-brand-700 underline" to="/register">Register</Link></p>
        <p>Received an activation code? <Link className="text-brand-700 underline" to="/activate">Activate your staff account</Link></p>
      </div>
    </AuthCard>
  );
}
