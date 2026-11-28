import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { type FormEvent, useRef, useState } from 'react';
import { Alert, Button, Card, Field, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import type { StaffMember } from '../../lib/api/types';
import { useSession } from '../../lib/auth/session';

/** Staff directory (ADR-002, ADR-011 §3). The UI mirrors the server's role rules; the server enforces them. */
export function StaffPage() {
  const session = useSession();
  const queryClient = useQueryClient();
  const staff = useQuery({ queryKey: ['staff'], queryFn: api.staff });
  const [code, setCode] = useState<{ name: string; code: string; expiresAt: string } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const addKey = useRef(crypto.randomUUID());
  const isOwner = session.role === 'OWNER';
  const refresh = () => queryClient.invalidateQueries({ queryKey: ['staff'] });

  const add = useMutation({
    mutationFn: (body: { email: string; displayName: string; role: 'MANAGER' | 'STAFF' }) => api.addStaff(addKey.current, body),
    onSuccess: () => {
      addKey.current = crypto.randomUUID();
      setError(null);
      void refresh();
    },
    onError: (e) => setError(errorMessage(e)),
  });
  const action = useMutation({
    mutationFn: async ({ kind, member }: { kind: 'code' | 'suspend' | 'reactivate' | 'promote' | 'demote'; member: StaffMember }) => {
      if (kind === 'code') {
        const issued = await api.activationCode(member.staffId);
        setCode({ name: member.displayName, code: issued.activationCode, expiresAt: issued.expiresAt });
        return;
      }
      if (kind === 'suspend') await api.suspend(member.staffId);
      if (kind === 'reactivate') await api.reactivate(member.staffId);
      if (kind === 'promote') await api.changeRole(member.staffId, member.version, 'MANAGER');
      if (kind === 'demote') await api.changeRole(member.staffId, member.version, 'STAFF');
    },
    onSuccess: () => {
      setError(null);
      void refresh();
    },
    onError: (e) => setError(errorMessage(e)),
  });

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    add.mutate({
      email: String(form.get('email') ?? '').trim(),
      displayName: String(form.get('displayName') ?? '').trim(),
      role: (String(form.get('role') ?? 'STAFF') as 'MANAGER' | 'STAFF'),
    });
    event.currentTarget.reset();
  }

  return (
    <>
      {error && <Alert>{error}</Alert>}
      {code && (
        <Alert kind="success">
          <p>Activation code for <strong>{code.name}</strong> (shown once):</p>
          <p className="my-2 font-mono text-2xl tracking-widest" data-testid="activation-code">{code.code}</p>
          <p className="text-xs">Valid until {new Date(code.expiresAt).toLocaleString()}. Share it privately; they activate at /activate.</p>
          <button type="button" className="mt-2 text-sm underline" onClick={() => setCode(null)}>Done</button>
        </Alert>
      )}
      <Card title="Add staff">
        <form onSubmit={submit} className="grid gap-x-4 sm:grid-cols-3">
          <Field label="Name" name="displayName" required maxLength={120} />
          <Field label="Email" name="email" type="email" required maxLength={254} />
          <div className="mb-4">
            <label htmlFor="role" className="mb-1 block text-sm font-medium">Role</label>
            <select id="role" name="role" className="w-full rounded-md border border-gray-300 px-3 py-2 text-sm" defaultValue="STAFF">
              <option value="STAFF">Staff</option>
              {isOwner && <option value="MANAGER">Manager</option>}
            </select>
          </div>
          <div className="sm:col-span-3"><Button type="submit" disabled={add.isPending}>{add.isPending ? 'Adding…' : 'Add staff member'}</Button></div>
        </form>
      </Card>
      <Card title="Staff directory">
        {staff.isPending && <Spinner />}
        {staff.isError && <Alert>{errorMessage(staff.error)}</Alert>}
        {staff.data && staff.data.items.length === 0 && <p className="text-sm text-muted">No staff yet.</p>}
        {staff.data && staff.data.items.length > 0 && (
          <table className="w-full text-left text-sm">
            <thead><tr className="border-b text-muted"><th className="py-2">Name</th><th>Email</th><th>Role</th><th>Status</th><th><span className="sr-only">Actions</span></th></tr></thead>
            <tbody>
              {staff.data.items.map((m) => {
                const manageable = m.role !== 'OWNER' && (isOwner || m.role === 'STAFF');
                return (
                  <tr key={m.staffId} className="border-b last:border-0">
                    <td className="py-2 font-medium">{m.displayName}</td>
                    <td>{m.email}</td>
                    <td>{m.role}{m.rolePending ? ` → ${m.rolePending}` : ''}</td>
                    <td>{m.status.replaceAll('_', ' ').toLowerCase()}</td>
                    <td className="space-x-2 py-2 text-right">
                      {manageable && m.status === 'PENDING_ACTIVATION' && (
                        <Button variant="secondary" onClick={() => action.mutate({ kind: 'code', member: m })}>Activation code</Button>
                      )}
                      {isOwner && manageable && m.status === 'ACTIVE' && (
                        <Button variant="secondary" onClick={() => action.mutate({ kind: m.role === 'STAFF' ? 'promote' : 'demote', member: m })}>
                          {m.role === 'STAFF' ? 'Make manager' : 'Make staff'}
                        </Button>
                      )}
                      {manageable && m.status === 'ACTIVE' && (
                        <Button variant="danger" onClick={() => action.mutate({ kind: 'suspend', member: m })}>Revoke access</Button>
                      )}
                      {manageable && m.status === 'SUSPENDED' && (
                        <Button variant="secondary" onClick={() => action.mutate({ kind: 'reactivate', member: m })}>Restore access</Button>
                      )}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        )}
      </Card>
    </>
  );
}
