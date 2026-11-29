import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { type FormEvent, useState } from 'react';
import { Link } from 'react-router';
import { Alert, Button, Card, Field, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import type { EngagementSettings } from '../../lib/api/types';
import { formatDateTime, shortId } from '../../lib/format';

const KIND: Record<string, string> = {
  BADGE_UNLOCKED: 'Badge unlocked', MISSION_COMPLETED: 'Mission completed', CHALLENGE_COMPLETED: 'Challenge completed', STREAK_MILESTONE: 'Streak milestone',
};

/** Engagement dashboard (OWNER, MANAGER): figures from real engagement data only, settings, streak participation. */
export function EngagementPage() {
  const summary = useQuery({ queryKey: ['engagement-summary'], queryFn: api.engagementSummary });
  const streaks = useQuery({ queryKey: ['engagement-streaks'], queryFn: () => api.streaks() });
  const ids = [...new Set([...(summary.data?.recentActivity ?? []).map((a) => a.customerId), ...(streaks.data?.items ?? []).map((s) => s.customerId)])];
  const customers = useQuery({ queryKey: ['customers-by-ids', ids], queryFn: () => api.customersByIds(ids), enabled: ids.length > 0 });
  const names = new Map((customers.data?.items ?? []).map((c) => [c.customerId, c.fullName]));
  const name = (id: string) => names.get(id) ?? `Customer ${shortId(id)}`;
  const s = summary.data;
  return (
    <>
      <Card title="Engagement" actions={<nav aria-label="Engagement sections" className="flex gap-3 text-sm">
        <Link className="text-brand-700 underline" to="/app/engagement/missions">Missions</Link>
        <Link className="text-brand-700 underline" to="/app/engagement/challenges">Challenges</Link>
        <Link className="text-brand-700 underline" to="/app/engagement/badges">Badges</Link>
      </nav>}>
        {summary.isPending && <Spinner label="Loading engagement…" />}
        {summary.isError && <Alert>{errorMessage(summary.error)}</Alert>}
        {s && (
          <section aria-label="Engagement metrics" className="grid grid-cols-2 gap-3 md:grid-cols-4">
            <Metric label="Active missions" value={s.activeMissions} />
            <Metric label="Missions completed" value={s.missionsCompleted} />
            <Metric label="Participating customers" value={s.participatingCustomers} />
            <Metric label="Completions (30 days)" value={s.completionsLast30Days} />
            <Metric label="Active streaks" value={s.activeStreaks} />
            <Metric label="Badges unlocked" value={s.badgesUnlocked} />
            <Metric label="Challenges completed" value={s.challengesCompleted} />
            <Metric label="Cancelled after completion" value={s.cancelledAfterCompletion} />
          </section>
        )}
      </Card>
      <Card title="Recent customer activity">
        {s && s.recentActivity.length === 0 && <p className="text-sm text-muted">No achievements yet. They appear when customers complete missions or unlock badges.</p>}
        {s && s.recentActivity.length > 0 && (
          <ul className="divide-y divide-gray-100 text-sm" aria-label="Recent activity">
            {s.recentActivity.map((a) => (
              <li key={a.achievementId} className="flex justify-between py-2">
                <span>{name(a.customerId)}: {KIND[a.kind] ?? a.kind}, <strong>{a.title}</strong></span>
                <span className="text-muted">{formatDateTime(a.unlockedAt)}</span>
              </li>
            ))}
          </ul>
        )}
      </Card>
      <Card title="Visit streaks">
        {streaks.isPending && <Spinner />}
        {streaks.isError && <Alert>{errorMessage(streaks.error)}</Alert>}
        {streaks.data && streaks.data.items.length === 0 && <p className="text-sm text-muted">No visit streaks yet.</p>}
        {streaks.data && streaks.data.items.length > 0 && (
          <table className="w-full text-left text-sm">
            <thead className="text-xs uppercase text-muted"><tr><th className="py-2">Customer</th><th>Current</th><th>Longest</th><th>Last visit</th><th>Status</th></tr></thead>
            <tbody className="divide-y divide-gray-100">
              {streaks.data.items.map((st) => (
                <tr key={st.customerId}><td className="py-2">{name(st.customerId)}</td><td>{st.current}</td><td>{st.longest}</td><td>{st.lastVisitDate ?? '—'}</td>
                  <td>{st.status === 'ACTIVE' ? 'Active' : st.status === 'BROKEN' ? 'Ended' : '—'}</td></tr>
              ))}
            </tbody>
          </table>
        )}
      </Card>
      <SettingsCard />
    </>
  );
}

function Metric({ label, value }: { label: string; value: number }) {
  return (
    <div className="rounded-lg border border-gray-200 bg-white p-4">
      <p className="text-xs text-muted">{label}</p>
      <p className="text-xl font-semibold">{value}</p>
    </div>
  );
}

function SettingsCard() {
  const settings = useQuery({ queryKey: ['engagement-settings'], queryFn: api.engagementSettings });
  if (settings.isPending) return <Spinner />;
  if (settings.isError) return <Alert>{errorMessage(settings.error)}</Alert>;
  return <SettingsForm key={settings.data.etag ?? '0'} current={settings.data.data} etag={settings.data.etag ?? settings.data.data.etag} />;
}

function SettingsForm({ current, etag }: { current: EngagementSettings; etag: string }) {
  const queryClient = useQueryClient();
  const [zone, setZone] = useState(current.timeZone);
  const [enabled, setEnabled] = useState(current.streak.enabled);
  const [gap, setGap] = useState(String(current.streak.allowedGapDays));
  const [milestones, setMilestones] = useState(current.streak.milestones.join(', '));
  const [minimum, setMinimum] = useState(current.streak.minimumPurchaseAmount);
  const [problem, setProblem] = useState<string | null>(null);
  const [saved, setSaved] = useState(false);
  const save = useMutation({
    mutationFn: () => api.updateEngagementSettings(etag, {
      timeZone: zone.trim(),
      streak: { enabled, allowedGapDays: Number(gap), milestones: milestones.split(',').map((m) => Number(m.trim())).filter((m) => m > 0),
        minimumPurchaseAmount: /^\d+(\.\d{1,2})?$/.test(minimum) ? Number(minimum).toFixed(2) : minimum },
    }),
    onSuccess: () => { setSaved(true); setProblem(null); void queryClient.invalidateQueries({ queryKey: ['engagement-settings'] }); },
    onError: (e) => { setSaved(false); setProblem(errorMessage(e)); },
  });
  function submit(e: FormEvent) {
    e.preventDefault();
    save.mutate();
  }
  return (
    <Card title="Streak and time-zone settings">
      {problem && <Alert>{problem}</Alert>}
      {saved && <Alert kind="success">Settings saved. Current progress and streaks are being recalculated.</Alert>}
      <form onSubmit={submit} noValidate>
        <Field label="Time zone" value={zone} onChange={(e) => setZone(e.target.value)} hint="Visits count on the café's calendar day, for example Asia/Kolkata" />
        <label className="mb-4 flex items-center gap-2 text-sm"><input type="checkbox" checked={enabled} onChange={(e) => setEnabled(e.target.checked)} /> Track visit streaks</label>
        <div className="grid gap-x-4 sm:grid-cols-3">
          <label className="mb-4 block text-sm">
            <span className="mb-1 block font-medium">Missed days allowed</span>
            <select className="w-full rounded-md border border-gray-300 px-3 py-2" value={gap} onChange={(e) => setGap(e.target.value)}>
              <option value="0">None (strict days in a row)</option><option value="1">1 day</option><option value="2">2 days</option><option value="3">3 days</option>
            </select>
          </label>
          <Field label="Milestones (days)" value={milestones} onChange={(e) => setMilestones(e.target.value)} hint="For example 3, 7, 14" />
          <Field label="Minimum purchase (₹)" inputMode="decimal" value={minimum} onChange={(e) => setMinimum(e.target.value)} />
        </div>
        <Button type="submit" disabled={save.isPending}>{save.isPending ? 'Saving…' : 'Save settings'}</Button>
      </form>
    </Card>
  );
}
