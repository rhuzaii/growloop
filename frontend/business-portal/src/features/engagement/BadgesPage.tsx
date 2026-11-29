import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { type FormEvent, useState } from 'react';
import { Link } from 'react-router';
import { Alert, Button, Card, Field, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import type { BadgeIcon, BadgeRequest, EngagementBadge } from '../../lib/api/types';
import { formatDateTime, shortId } from '../../lib/format';
import { ConfirmButton } from '../loyalty/ConfirmButton';
import { BADGE_METRICS, badgeConditionText, ICONS } from './engagementFormat';

type BadgeMetric = BadgeRequest['condition']['metric'];

/** Badges (OWNER, MANAGER): unlocked once per customer by the server, never revoked (E10). */
export function BadgesPage() {
  const badges = useQuery({ queryKey: ['engagement-badges'], queryFn: api.engagementBadges });
  const [creating, setCreating] = useState(false);
  return (
    <>
      <Card title="Badges" actions={!creating && <Button onClick={() => setCreating(true)}>Create badge</Button>}>
        <p className="mb-3 text-sm"><Link className="text-brand-700 underline" to="/app/engagement">Engagement overview</Link></p>
        <p className="mb-3 text-sm text-muted">Customers unlock a badge once, when they reach its condition. Unlocked badges are never taken away.</p>
        {badges.isPending && <Spinner label="Loading badges…" />}
        {badges.isError && <Alert>{errorMessage(badges.error)}</Alert>}
        {badges.data && badges.data.length === 0 && !creating && <p className="text-sm text-muted">No badges yet. Try "First Visit" (1 visit).</p>}
      </Card>
      {creating && <BadgeForm onDone={() => setCreating(false)} />}
      <div className="grid gap-4 md:grid-cols-2">
        {badges.data?.map((b) => <BadgeCard key={b.badgeId} badge={b} />)}
      </div>
    </>
  );
}

function BadgeForm({ onDone }: { onDone: () => void }) {
  const queryClient = useQueryClient();
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [icon, setIcon] = useState<BadgeIcon>('CUP');
  const [metric, setMetric] = useState<BadgeMetric>('VISIT_COUNT');
  const [threshold, setThreshold] = useState('1');
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [problem, setProblem] = useState<string | null>(null);
  const save = useMutation({
    mutationFn: (body: BadgeRequest) => api.createBadge(body),
    onSuccess: () => { void queryClient.invalidateQueries({ queryKey: ['engagement-badges'] }); onDone(); },
    onError: (e) => setProblem(errorMessage(e)),
  });
  function submit(e: FormEvent) {
    e.preventDefault();
    const found: Record<string, string> = {};
    if (!name.trim()) found.name = 'Enter a name.';
    if (!/^[1-9]\d{0,4}$/.test(threshold.trim())) found.threshold = 'Enter a whole number from 1.';
    setErrors(found);
    setProblem(null);
    if (Object.keys(found).length === 0) {
      save.mutate({ name: name.trim(), description: description.trim() || null, icon, condition: { metric, threshold: Number(threshold) } });
    }
  }
  return (
    <Card title="Create badge">
      {problem && <Alert>{problem}</Alert>}
      <form onSubmit={submit} noValidate>
        <Field label="Badge name" value={name} maxLength={60} onChange={(e) => setName(e.target.value)} error={errors.name} />
        <Field label="Description (optional)" value={description} maxLength={300} onChange={(e) => setDescription(e.target.value)} />
        <div className="grid gap-x-4 sm:grid-cols-3">
          <label className="mb-4 block text-sm">
            <span className="mb-1 block font-medium">Icon</span>
            <select className="w-full rounded-md border border-gray-300 px-3 py-2" value={icon} onChange={(e) => setIcon(e.target.value as BadgeIcon)}>
              {(Object.keys(ICONS) as BadgeIcon[]).map((i) => <option key={i} value={i}>{ICONS[i]} {i.toLowerCase()}</option>)}
            </select>
          </label>
          <label className="mb-4 block text-sm">
            <span className="mb-1 block font-medium">Unlocks on</span>
            <select className="w-full rounded-md border border-gray-300 px-3 py-2" value={metric} onChange={(e) => setMetric(e.target.value as BadgeMetric)}>
              {BADGE_METRICS.map((m) => <option key={m.value} value={m.value}>{m.label}</option>)}
            </select>
          </label>
          <Field label="Threshold" inputMode="numeric" value={threshold} onChange={(e) => setThreshold(e.target.value)} error={errors.threshold} />
        </div>
        <p className="mb-4 rounded-md border border-gray-200 bg-gray-50 p-3 text-sm" aria-label="Preview">
          {ICONS[icon]} {name.trim() || 'Badge'}: {badgeConditionText(metric, Number(threshold) || 0)}
        </p>
        <div className="flex gap-3">
          <Button type="button" variant="secondary" onClick={onDone}>Cancel</Button>
          <Button type="submit" disabled={save.isPending}>{save.isPending ? 'Saving…' : 'Save as draft'}</Button>
        </div>
      </form>
    </Card>
  );
}

function BadgeCard({ badge: b }: { badge: EngagementBadge }) {
  const queryClient = useQueryClient();
  const [problem, setProblem] = useState<string | null>(null);
  const [showUnlocks, setShowUnlocks] = useState(false);
  const unlocks = useQuery({ queryKey: ['badge-unlocks', b.badgeId], queryFn: () => api.badgeUnlocks(b.badgeId), enabled: showUnlocks });
  const action = useMutation({
    mutationFn: (a: 'activate' | 'deactivate') => api.badgeAction(b.badgeId, a),
    onSuccess: () => { setProblem(null); void queryClient.invalidateQueries({ queryKey: ['engagement-badges'] }); },
    onError: (e) => setProblem(errorMessage(e)),
  });
  return (
    <Card title={`${ICONS[b.icon]} ${b.name}`} actions={<span className="text-xs font-medium text-muted">{b.status}</span>}>
      {problem && <Alert>{problem}</Alert>}
      <p className="mb-2 text-sm">{badgeConditionText(b.condition.metric, b.condition.threshold)}</p>
      {b.description && <p className="mb-2 text-sm text-muted">{b.description}</p>}
      <p className="mb-3 text-sm">Unlocked by {b.unlocks} customer{b.unlocks === 1 ? '' : 's'}</p>
      <div className="flex flex-wrap gap-2">
        {b.status !== 'ACTIVE' && <ConfirmButton label="Activate" variant="primary" confirmLabel="Yes, activate" pending={action.isPending}
          onConfirm={() => action.mutate('activate')} question="Activate this badge? Its condition cannot change afterwards." />}
        {b.status === 'ACTIVE' && <ConfirmButton label="Deactivate" confirmLabel="Yes, deactivate" pending={action.isPending}
          onConfirm={() => action.mutate('deactivate')} question="Deactivate? Nobody new unlocks it; existing unlocks are kept." />}
        <Button variant="secondary" onClick={() => setShowUnlocks(!showUnlocks)}>{showUnlocks ? 'Hide unlocks' : 'View unlocks'}</Button>
      </div>
      {showUnlocks && (
        <div className="mt-3 text-sm">
          {unlocks.isPending && <Spinner />}
          {unlocks.isError && <Alert>{errorMessage(unlocks.error)}</Alert>}
          {unlocks.data && unlocks.data.items.length === 0 && <p className="text-muted">Nobody has unlocked it yet.</p>}
          <ul className="divide-y divide-gray-100">
            {unlocks.data?.items.map((a) => <li key={a.achievementId} className="py-1">Customer {shortId(a.customerId)}, {formatDateTime(a.unlockedAt)}</li>)}
          </ul>
        </div>
      )}
    </Card>
  );
}
