import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { type FormEvent, useState } from 'react';
import { Link } from 'react-router';
import { Alert, Button, Card, Field, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';

/** Own profile (the verified mobile number is read-only) and marketing consent (separate from transactional messages). */
export function ProfilePage() {
  const queryClient = useQueryClient();
  const profile = useQuery({ queryKey: ['me'], queryFn: api.me });
  const prefs = useQuery({ queryKey: ['prefs'], queryFn: api.preferences });
  const [message, setMessage] = useState<{ kind: 'error' | 'success'; text: string } | null>(null);
  const save = useMutation({
    mutationFn: api.updateProfile,
    onSuccess: () => { setMessage({ kind: 'success', text: 'Profile saved.' }); void queryClient.invalidateQueries({ queryKey: ['me'] }); },
    onError: (e) => setMessage({ kind: 'error', text: errorMessage(e) }),
  });
  const consent = useMutation({
    mutationFn: api.updatePreferences,
    onSuccess: () => void queryClient.invalidateQueries({ queryKey: ['prefs'] }),
    onError: (e) => setMessage({ kind: 'error', text: errorMessage(e) }),
  });

  if (profile.isPending) return <Spinner />;
  if (profile.isError) return <Alert>{errorMessage(profile.error)}</Alert>;
  const p = profile.data;

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    save.mutate({
      fullName: String(form.get('fullName') ?? '').trim(),
      email: String(form.get('email') ?? '').trim() || null,
      dateOfBirth: String(form.get('dateOfBirth') ?? '') || null,
    });
  }

  return (
    <>
      <h2 className="mb-6 text-2xl font-semibold">Your profile</h2>
      {message && <Alert kind={message.kind}>{message.text}</Alert>}
      <Card title="Details">
        <form onSubmit={submit}>
          <Field label="Mobile number" value={p.mobileNumber} readOnly disabled hint="Verified by code; cannot be changed." />
          <Field label="Full name" name="fullName" defaultValue={p.fullName} required maxLength={120} />
          <Field label="Email (optional)" name="email" type="email" defaultValue={p.email ?? ''} maxLength={254} />
          <Field label="Date of birth (optional)" name="dateOfBirth" type="date" defaultValue={p.dateOfBirth ?? ''} />
          <Button type="submit" className="w-full" disabled={save.isPending}>{save.isPending ? 'Saving…' : 'Save'}</Button>
        </form>
      </Card>
      <Card title="Offers and news">
        {prefs.data && (
          <label className="flex items-start gap-2 text-sm">
            <input type="checkbox" className="mt-1" checked={prefs.data.marketingConsent} disabled={consent.isPending}
              onChange={(e) => consent.mutate(e.target.checked)} />
            <span>Send me offers and news. Messages about your account and rewards are always sent.</span>
          </label>
        )}
      </Card>
      <Card title="Delete account">
        <p className="mb-3 text-sm">Delete your account and your personal details. This cannot be undone.</p>
        <Link to="/home/profile/delete" className="inline-block rounded-md border border-red-300 bg-white px-4 py-2 text-sm font-medium text-red-700 hover:bg-red-50">
          Delete my account…
        </Link>
      </Card>
    </>
  );
}
