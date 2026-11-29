import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { type FormEvent, useState } from 'react';
import { Link } from 'react-router';
import { Alert, Button, Card, Field, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import type { Challenge } from '../../lib/api/types';
import { endOfDayIst, formatDateTime, shortId, startOfDayIst } from '../../lib/format';
import { ConfirmButton } from '../loyalty/ConfirmButton';
import { STATUS_BADGE } from './engagementFormat';

/** Challenges (OWNER, MANAGER): a group of missions completed together. */
export function ChallengesPage() {
  const challenges = useQuery({ queryKey: ['challenges'], queryFn: api.challenges });
  const [creating, setCreating] = useState(false);
  return (
    <>
      <Card title="Challenges" actions={!creating && <Button onClick={() => setCreating(true)}>Create challenge</Button>}>
        <p className="mb-3 text-sm"><Link className="text-brand-700 underline" to="/app/engagement">Engagement overview</Link></p>
        <p className="mb-3 text-sm text-muted">A challenge is completed when a customer completes every mission in it.</p>
        {challenges.isPending && <Spinner label="Loading challenges…" />}
        {challenges.isError && <Alert>{errorMessage(challenges.error)}</Alert>}
        {challenges.data && challenges.data.items.length === 0 && !creating && <p className="text-sm text-muted">No challenges yet.</p>}
      </Card>
      {creating && <ChallengeForm onDone={() => setCreating(false)} />}
      {challenges.data?.items.map((c) => <ChallengeCard key={c.challengeId} challenge={c} />)}
    </>
  );
}

function ChallengeForm({ onDone }: { onDone: () => void }) {
  const queryClient = useQueryClient();
  const missions = useQuery({ queryKey: ['missions', 'selectable'], queryFn: () => api.missions({ size: 100 }) });
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [selected, setSelected] = useState<string[]>([]);
  const [startsOn, setStartsOn] = useState(new Date().toISOString().slice(0, 10));
  const [endsOn, setEndsOn] = useState('');
  const [participation, setParticipation] = useState<'AUTO' | 'JOIN_REQUIRED'>('JOIN_REQUIRED');
  const [bonus, setBonus] = useState('');
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [problem, setProblem] = useState<string | null>(null);
  const save = useMutation({
    mutationFn: () => api.createChallenge({
      name: name.trim(), description: description.trim() || null, missionIds: selected, startsAt: startOfDayIst(startsOn),
      endsAt: endsOn ? endOfDayIst(endsOn) : null, participation,
      outcome: bonus.trim() ? { kind: 'LOYALTY_BONUS', amount: Number(bonus) } : { kind: 'NONE', amount: null },
    }),
    onSuccess: () => { void queryClient.invalidateQueries({ queryKey: ['challenges'] }); onDone(); },
    onError: (e) => setProblem(errorMessage(e)),
  });
  function submit(e: FormEvent) {
    e.preventDefault();
    const found: Record<string, string> = {};
    if (!name.trim()) found.name = 'Enter a name.';
    if (selected.length < 2 || selected.length > 5) found.missions = 'Choose 2 to 5 missions.';
    if (!startsOn) found.startsOn = 'Choose a start date.';
    if (endsOn && endsOn < startsOn) found.endsOn = 'The last day must be on or after the start date.';
    if (bonus.trim() && !/^[1-9]\d{0,5}$/.test(bonus.trim())) found.bonus = 'Enter a whole number from 1, or leave empty.';
    setErrors(found);
    setProblem(null);
    if (Object.keys(found).length === 0) save.mutate();
  }
  const usable = (missions.data?.items ?? []).filter((m) => m.status !== 'ARCHIVED' && m.status !== 'ENDED');
  return (
    <Card title="Create challenge">
      {problem && <Alert>{problem}</Alert>}
      <form onSubmit={submit} noValidate>
        <Field label="Challenge name" value={name} maxLength={80} onChange={(e) => setName(e.target.value)} error={errors.name} />
        <Field label="Description (optional)" value={description} maxLength={500} onChange={(e) => setDescription(e.target.value)} />
        <fieldset className="mb-4 text-sm">
          <legend className="mb-1 font-medium">Missions in this challenge</legend>
          {missions.isPending && <Spinner />}
          {usable.length === 0 && missions.data && <p className="text-muted">Create at least two missions first.</p>}
          {usable.map((m) => (
            <label key={m.missionId} className="block">
              <input type="checkbox" checked={selected.includes(m.missionId)}
                onChange={(e) => setSelected(e.target.checked ? [...selected, m.missionId] : selected.filter((id) => id !== m.missionId))} /> {m.name} ({m.status.toLowerCase()})
            </label>
          ))}
          {errors.missions && <p className="mt-1 text-red-700">{errors.missions}</p>}
        </fieldset>
        <div className="grid gap-x-4 sm:grid-cols-2">
          <Field label="Starts on" type="date" value={startsOn} onChange={(e) => setStartsOn(e.target.value)} error={errors.startsOn} />
          <Field label="Last day (optional)" type="date" value={endsOn} onChange={(e) => setEndsOn(e.target.value)} error={errors.endsOn} />
        </div>
        <div className="mb-4 text-sm">
          <span className="mb-1 block font-medium">Who takes part</span>
          <label className="mr-4"><input type="radio" name="challenge-participation" checked={participation === 'JOIN_REQUIRED'}
            onChange={() => setParticipation('JOIN_REQUIRED')} /> Customers join first</label>
          <label><input type="radio" name="challenge-participation" checked={participation === 'AUTO'} onChange={() => setParticipation('AUTO')} /> Everyone automatically</label>
        </div>
        <Field label="Bonus stamps or points on completion (optional)" inputMode="numeric" value={bonus} onChange={(e) => setBonus(e.target.value)} error={errors.bonus} />
        <div className="flex gap-3">
          <Button type="button" variant="secondary" onClick={onDone}>Cancel</Button>
          <Button type="submit" disabled={save.isPending}>{save.isPending ? 'Saving…' : 'Save as draft'}</Button>
        </div>
      </form>
    </Card>
  );
}

function ChallengeCard({ challenge: c }: { challenge: Challenge }) {
  const queryClient = useQueryClient();
  const [problem, setProblem] = useState<string | null>(null);
  const [showPeople, setShowPeople] = useState(false);
  const people = useQuery({ queryKey: ['challenge-participants', c.challengeId], queryFn: () => api.challengeParticipants(c.challengeId), enabled: showPeople });
  const action = useMutation({
    mutationFn: (a: 'activate' | 'end' | 'archive') => api.challengeAction(c.challengeId, a),
    onSuccess: () => { setProblem(null); void queryClient.invalidateQueries({ queryKey: ['challenges'] }); },
    onError: (e) => setProblem(errorMessage(e)),
  });
  return (
    <Card title={c.name} actions={<span className={`rounded-full px-2 py-0.5 text-xs font-medium ${STATUS_BADGE[c.status]}`}>{c.status}</span>}>
      {problem && <Alert>{problem}</Alert>}
      <dl className="mb-4 grid grid-cols-1 gap-3 text-sm sm:grid-cols-3">
        <div className="sm:col-span-3"><dt className="text-muted">Missions</dt><dd>{c.missions.map((m) => m.name).join(', ')}</dd></div>
        <div><dt className="text-muted">Runs</dt><dd>{formatDateTime(c.startsAt)}{c.endsAt ? ` → ${formatDateTime(c.endsAt)}` : ''}</dd></div>
        <div><dt className="text-muted">Reward</dt><dd>{c.outcome.kind === 'LOYALTY_BONUS' ? `${c.outcome.amount} bonus stamps or points` : 'None'}</dd></div>
        <div><dt className="text-muted">Participants / completed</dt><dd>{c.participants} / {c.completions}</dd></div>
      </dl>
      <div className="flex flex-wrap gap-2">
        {c.status === 'DRAFT' && <ConfirmButton label="Activate" variant="primary" confirmLabel="Yes, activate" pending={action.isPending}
          onConfirm={() => action.mutate('activate')} question="Activate this challenge? Its missions must be active." />}
        {c.status === 'ACTIVE' && <ConfirmButton label="End" variant="danger" confirmLabel="Yes, end" pending={action.isPending}
          onConfirm={() => action.mutate('end')} question="End this challenge? Completions are kept." />}
        {(c.status === 'DRAFT' || c.status === 'ENDED') && <ConfirmButton label="Archive" variant="danger" confirmLabel="Yes, archive"
          pending={action.isPending} onConfirm={() => action.mutate('archive')} question="Archive this challenge? History is kept." />}
        <Button variant="secondary" onClick={() => setShowPeople(!showPeople)}>{showPeople ? 'Hide participants' : 'View participants'}</Button>
      </div>
      {showPeople && (
        <div className="mt-4 text-sm">
          {people.isPending && <Spinner />}
          {people.isError && <Alert>{errorMessage(people.error)}</Alert>}
          {people.data && people.data.items.length === 0 && <p className="text-muted">No participants yet.</p>}
          <ul className="divide-y divide-gray-100">
            {people.data?.items.map((p) => (
              <li key={p.customerId} className="py-2">Customer {shortId(p.customerId)}: {p.progress.percent}%{p.status === 'COMPLETED' ? ', completed' : ''}</li>
            ))}
          </ul>
        </div>
      )}
    </Card>
  );
}
