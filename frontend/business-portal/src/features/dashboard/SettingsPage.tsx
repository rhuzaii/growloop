import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { type FormEvent, useState } from 'react';
import { Alert, Button, Card, Field, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import { useSession } from '../../lib/auth/session';

/** Business profile settings with optimistic concurrency (If-Match/ETag, Phase 2 C9). Slug/status: owner only. */
export function SettingsPage() {
  const session = useSession();
  const queryClient = useQueryClient();
  const profile = useQuery({ queryKey: ['business-with-etag'], queryFn: api.myBusiness });
  const [message, setMessage] = useState<{ kind: 'error' | 'success'; text: string } | null>(null);
  const done = (text: string) => {
    setMessage({ kind: 'success', text });
    void queryClient.invalidateQueries();
  };
  const fail = (e: unknown) => setMessage({ kind: 'error', text: errorMessage(e) });

  const save = useMutation({
    mutationFn: (form: FormData) => api.updateBusiness(profile.data?.etag ?? '', {
      name: String(form.get('name') ?? '').trim(),
      description: String(form.get('description') ?? '').trim() || null,
      phone: String(form.get('phone') ?? '').trim() || null,
      operatingHours: String(form.get('operatingHours') ?? '').trim() || null,
      address: profile.data?.data.address ?? null,
      logoUrl: profile.data?.data.logoUrl ?? null,
    }),
    onSuccess: () => done('Profile saved.'),
    onError: fail,
  });
  const slug = useMutation({
    mutationFn: (value: string) => api.changeJoinSlug(profile.data?.etag ?? '', value),
    onSuccess: () => done('Join link changed. Print the new QR code — the old one no longer works.'),
    onError: fail,
  });
  const status = useMutation({
    mutationFn: (value: 'ACTIVE' | 'INACTIVE') => api.changeStatus(profile.data?.etag ?? '', value),
    onSuccess: () => done('Status updated.'),
    onError: fail,
  });

  if (profile.isPending) return <Spinner />;
  if (profile.isError) return <Alert>{errorMessage(profile.error)}</Alert>;
  const b = profile.data.data;
  const isOwner = session.role === 'OWNER';

  return (
    <>
      {message && <Alert kind={message.kind}>{message.text}</Alert>}
      <Card title="Café profile">
        <form key={b.version} onSubmit={(e: FormEvent<HTMLFormElement>) => { e.preventDefault(); save.mutate(new FormData(e.currentTarget)); }}>
          <Field label="Name" name="name" defaultValue={b.name} required minLength={2} maxLength={120} />
          <Field label="Description" name="description" defaultValue={b.description ?? ''} maxLength={500} />
          <Field label="Phone" name="phone" defaultValue={b.phone ?? ''} placeholder="+918041234567" pattern="\+[1-9][0-9]{7,14}" />
          <Field label="Opening hours" name="operatingHours" defaultValue={b.operatingHours ?? ''} maxLength={300} />
          <Button type="submit" disabled={save.isPending}>{save.isPending ? 'Saving…' : 'Save'}</Button>
        </form>
      </Card>
      {isOwner && (
        <Card title="Join link and status">
          <form key={`slug-${b.version}`} onSubmit={(e: FormEvent<HTMLFormElement>) => {
            e.preventDefault();
            slug.mutate(String(new FormData(e.currentTarget).get('joinSlug') ?? '').trim());
          }}>
            <Field label="Join link name" name="joinSlug" defaultValue={b.joinSlug} pattern="[a-z0-9][a-z0-9-]{1,58}[a-z0-9]"
              hint="Lowercase letters, digits and hyphens. Changing it invalidates printed QR codes." required />
            <Button type="submit" variant="secondary" disabled={slug.isPending}>Change join link</Button>
          </form>
          <div className="mt-6 flex items-center gap-3 text-sm">
            <span>Status: <strong>{b.status}</strong></span>
            {b.status === 'ACTIVE' && <Button variant="danger" onClick={() => status.mutate('INACTIVE')}>Stop accepting new members</Button>}
            {b.status === 'INACTIVE' && <Button variant="secondary" onClick={() => status.mutate('ACTIVE')}>Accept new members</Button>}
          </div>
        </Card>
      )}
    </>
  );
}
