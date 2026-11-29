import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { type FormEvent, useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { Alert, Button, Card, Field, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import type { Metric, Mission, MissionRequest } from '../../lib/api/types';
import { formatMoney } from '../../lib/format';
import { goalText, METRIC_LABEL, MISSION_TYPES } from './engagementFormat';
import { buildMissionRequest, EMPTY_MISSION, fromMission, type GoalState, type MissionFormState } from './missionForm';

const METRICS = Object.keys(METRIC_LABEL) as Metric[];

/** Create a mission, or edit one (a draft fully; an activated mission only its details, E5). */
export function MissionFormPage() {
  const { missionId } = useParams();
  const existing = useQuery({ queryKey: ['mission', missionId], queryFn: () => api.mission(missionId as string), enabled: !!missionId });
  if (missionId && existing.isPending) return <Spinner label="Loading mission…" />;
  if (missionId && existing.isError) return <Alert>{errorMessage(existing.error)}</Alert>;
  return <MissionForm key={existing.data?.etag ?? 'new'} existing={existing.data} />;
}

function MissionForm({ existing }: { existing: Mission | undefined }) {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [form, setForm] = useState<MissionFormState>(existing ? fromMission(existing) : EMPTY_MISSION);
  const [errors, setErrors] = useState<Partial<Record<string, string>>>({});
  const [problem, setProblem] = useState<string | null>(null);
  const locked = existing?.everActivated ?? false;
  const set = <K extends keyof MissionFormState>(key: K, value: MissionFormState[K]) => setForm({ ...form, [key]: value });
  const setGoal = (i: number, change: Partial<GoalState>) => set('goals', form.goals.map((g, n) => (n === i ? { ...g, ...change } : g)));
  const save = useMutation({
    mutationFn: (r: MissionRequest) => existing ? api.updateMission(existing.missionId, existing.etag, r) : api.createMission(r),
    onSuccess: () => { void queryClient.invalidateQueries({ queryKey: ['missions'] }); void navigate('/app/engagement/missions'); },
    onError: (e) => setProblem(errorMessage(e)),
  });
  function changeType(type: MissionFormState['type']) {
    if (type === 'COMBINATION') {
      setForm({ ...form, type, goals: [{ metric: 'VISIT_COUNT', target: '3', withinDays: '' }, { metric: 'PURCHASE_COUNT', target: '2', withinDays: '' }] });
    } else {
      setForm({ ...form, type, goals: [{ metric: type, target: form.goals[0]?.target ?? '3', withinDays: '' }] });
    }
  }
  function submit(e: FormEvent) {
    e.preventDefault();
    const { request, errors: found } = buildMissionRequest(form);
    setErrors(found);
    setProblem(null);
    if (request) save.mutate(request);
  }
  const built = buildMissionRequest(form).request;
  return (
    <Card title={existing ? (locked ? 'Edit mission details' : 'Edit draft mission') : 'Create mission'}>
      {locked && <Alert kind="info">This mission has been activated: its goals are locked. You can change the name, description, category, end date and participant limit.</Alert>}
      {problem && <Alert>{problem}</Alert>}
      <form onSubmit={submit} noValidate>
        <Field label="Mission name" value={form.name} maxLength={80} onChange={(e) => set('name', e.target.value)} error={errors.name} placeholder="e.g. Three-visit week" />
        <Field label="Description (optional)" value={form.description} maxLength={500} onChange={(e) => set('description', e.target.value)} />
        <Field label="Category (optional)" value={form.category} maxLength={40} onChange={(e) => set('category', e.target.value)} />
        <fieldset disabled={locked}>
          <div className="mb-4 text-sm">
            <label htmlFor="mission-type" className="mb-1 block font-medium">Mission type</label>
            <select id="mission-type" className="w-full rounded-md border border-gray-300 px-3 py-2" value={form.type}
              onChange={(e) => changeType(e.target.value as MissionFormState['type'])}>
              {MISSION_TYPES.map((t) => <option key={t.value} value={t.value}>{t.label}</option>)}
            </select>
          </div>
          {form.goals.map((g, i) => (
            <div key={i} className="mb-2 grid gap-x-4 sm:grid-cols-3">
              {form.type === 'COMBINATION' ? (
                <div className="mb-4 text-sm">
                  <label htmlFor={`metric-${i}`} className="mb-1 block font-medium">Goal {i + 1}</label>
                  <select id={`metric-${i}`} className="w-full rounded-md border border-gray-300 px-3 py-2" value={g.metric}
                    onChange={(e) => setGoal(i, { metric: e.target.value as Metric })}>
                    {METRICS.map((m) => <option key={m} value={m}>{METRIC_LABEL[m]}</option>)}
                  </select>
                </div>
              ) : <p className="mb-4 pt-6 text-sm font-medium">{METRIC_LABEL[g.metric]}</p>}
              <Field label={form.type === 'COMBINATION' ? `Target ${i + 1}` : 'Target'} inputMode="numeric" value={g.target}
                onChange={(e) => setGoal(i, { target: e.target.value })} error={errors[`goal${i}`]} />
              {g.metric === 'PURCHASE_COUNT' && (
                <Field label="Within days (optional)" inputMode="numeric" value={g.withinDays} onChange={(e) => setGoal(i, { withinDays: e.target.value })}
                  error={errors[`within${i}`]} />
              )}
            </div>
          ))}
          {form.type === 'COMBINATION' && form.goals.length < 3 && (
            <Button type="button" variant="secondary" className="mb-4"
              onClick={() => set('goals', [...form.goals, { metric: 'CONSECUTIVE_VISIT_DAYS', target: '2', withinDays: '' }])}>Add a goal</Button>
          )}
          {errors.goals && <p className="mb-4 text-sm text-red-700">{errors.goals}</p>}
          <Field label="Minimum purchase that counts (₹)" inputMode="decimal" value={form.minimum} onChange={(e) => set('minimum', e.target.value)} error={errors.minimum} />
          <Field label="Starts on" type="date" value={form.startsOn} onChange={(e) => set('startsOn', e.target.value)} error={errors.startsOn} />
          <div className="mb-4 text-sm">
            <span className="mb-1 block font-medium">Who takes part</span>
            <label className="mr-4"><input type="radio" name="participation" checked={form.participation === 'JOIN_REQUIRED'}
              onChange={() => set('participation', 'JOIN_REQUIRED')} /> Customers join first</label>
            <label><input type="radio" name="participation" checked={form.participation === 'AUTO'} onChange={() => set('participation', 'AUTO')} /> Everyone automatically</label>
          </div>
          <Field label="Bonus stamps or points on completion (optional)" inputMode="numeric" value={form.bonus} onChange={(e) => set('bonus', e.target.value)}
            error={errors.bonus} hint="Credited by your loyalty program. Leave empty for no bonus." />
        </fieldset>
        <div className="grid gap-x-4 sm:grid-cols-2">
          <Field label="Last day (optional)" type="date" value={form.endsOn} onChange={(e) => set('endsOn', e.target.value)} error={errors.endsOn} />
          <Field label="Participant limit (optional)" inputMode="numeric" value={form.maxParticipants} onChange={(e) => set('maxParticipants', e.target.value)}
            error={errors.maxParticipants} />
        </div>
        <section aria-label="Preview" className="mb-4 rounded-md border border-gray-200 bg-gray-50 p-3 text-sm">
          {built ? <p>{built.name}: {built.goals.map(goalText).join(' and ')}{Number(built.minimumPurchaseAmount) > 0 ? ` (purchases of ${formatMoney(built.minimumPurchaseAmount)} or more)` : ''}.
            {built.outcome.kind === 'LOYALTY_BONUS' ? ` Reward: ${built.outcome.amount} bonus stamps or points.` : ''}</p>
            : <p className="text-muted">Complete the form to see a preview.</p>}
        </section>
        <div className="flex gap-3">
          <Link to="/app/engagement/missions"><Button type="button" variant="secondary">Cancel</Button></Link>
          <Button type="submit" disabled={save.isPending}>{save.isPending ? 'Saving…' : 'Save'}</Button>
        </div>
      </form>
    </Card>
  );
}
