import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { type FormEvent, useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { Alert, Button, Card, Field, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import type { LoyaltyProgramDetail, PreviewResponse, ProgramRequest } from '../../lib/api/types';
import { formatMoney } from '../../lib/format';
import { buildRequest, EMPTY, type FormState, fromProgram } from './programForm';
import { ruleSummary, unit } from './loyaltyFormat';

const SAMPLES = ['99.00', '100.00', '250.00', '520.00'];

/** Create a program, or edit one: a draft in place, an activated program as a new version (ADR-010 §3). */
export function ProgramFormPage() {
  const { programId } = useParams();
  const existing = useQuery({ queryKey: ['loyalty-program', programId], queryFn: () => api.loyaltyProgram(programId as string), enabled: !!programId });
  if (programId && existing.isPending) return <Spinner label="Loading program…" />;
  if (programId && existing.isError) return <Alert>{errorMessage(existing.error)}</Alert>;
  return <ProgramForm key={existing.data?.etag ?? 'new'} existing={existing.data} />;
}

function ProgramForm({ existing }: { existing: LoyaltyProgramDetail | undefined }) {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [form, setForm] = useState<FormState>(existing ? fromProgram(existing) : EMPTY);
  const [errors, setErrors] = useState<Partial<Record<keyof FormState, string>>>({});
  const [problem, setProblem] = useState<string | null>(null);
  const [preview, setPreview] = useState<PreviewResponse | null>(null);
  const typeLocked = existing?.everActivated ?? false;
  const set = (key: keyof FormState) => (value: string) => {
    setForm({ ...form, [key]: value });
    setPreview(null);
  };

  const save = useMutation({
    mutationFn: (request: ProgramRequest) => existing ? api.updateProgram(existing.programId, existing.etag, request) : api.createProgram(request),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['loyalty-programs'] });
      void queryClient.invalidateQueries({ queryKey: ['loyalty-program'] });
      void navigate('/app/loyalty');
    },
    onError: (e) => setProblem(errorMessage(e)),
  });
  const previewMutation = useMutation({
    mutationFn: (request: ProgramRequest) => api.previewProgram({ type: request.type, earningRule: request.earningRule, amounts: SAMPLES }),
    onSuccess: setPreview,
    onError: (e) => setProblem(errorMessage(e)),
  });

  function validated(): ProgramRequest | null {
    const { request, errors: found } = buildRequest(form);
    setErrors(found);
    setProblem(null);
    return request ?? null;
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const request = validated();
    if (request) save.mutate(request);
  }

  const built = buildRequest(form).request;
  return (
    <Card title={existing ? (existing.everActivated ? 'Change program rules' : 'Edit draft program') : 'Create loyalty program'}>
      {existing?.everActivated && (
        <Alert kind="info">Saving creates version {existing.versionCount + 1}, in force from now. Earlier purchases keep the rules they earned under.</Alert>
      )}
      {problem && <Alert>{problem}</Alert>}
      <form onSubmit={submit} noValidate>
        <Field label="Program name" value={form.name} maxLength={80} onChange={(e) => set('name')(e.target.value)} error={errors.name} />
        <Field label="Description (optional)" value={form.description} maxLength={500} onChange={(e) => set('description')(e.target.value)} />
        <fieldset className="mb-4" disabled={typeLocked}>
          <legend className="mb-1 text-sm font-medium">Loyalty type{typeLocked ? ' (cannot change after activation)' : ''}</legend>
          <label className="mr-4 text-sm"><input type="radio" name="type" checked={form.type === 'STAMPS'} onChange={() => set('type')('STAMPS')} /> Stamp card</label>
          <label className="text-sm"><input type="radio" name="type" checked={form.type === 'POINTS'} onChange={() => set('type')('POINTS')} /> Points</label>
        </fieldset>
        {form.type === 'POINTS' && (
          <div className="grid gap-x-4 sm:grid-cols-2">
            <Field label="Points per step" inputMode="numeric" value={form.pointsPerStep} onChange={(e) => set('pointsPerStep')(e.target.value)}
              error={errors.pointsPerStep} hint="Whole points, 1–10,000" />
            <Field label="For every (₹)" inputMode="decimal" value={form.amountStep} onChange={(e) => set('amountStep')(e.target.value)}
              error={errors.amountStep} hint="Points are rounded down" />
          </div>
        )}
        <Field label="Minimum purchase (₹)" inputMode="decimal" value={form.minimum} onChange={(e) => set('minimum')(e.target.value)}
          error={errors.minimum} hint={form.type === 'STAMPS' ? 'One stamp per purchase of at least this amount' : 'Smaller purchases earn nothing'} />
        <Field label={form.type === 'STAMPS' ? 'Stamps for a reward' : 'Points for a reward'} inputMode="numeric" value={form.rewardThreshold}
          onChange={(e) => set('rewardThreshold')(e.target.value)} error={errors.rewardThreshold} hint="Shown to customers as their progress target" />
        <div className="grid gap-x-4 sm:grid-cols-2">
          <Field label="Starts on (optional)" type="date" value={form.startsAt} onChange={(e) => set('startsAt')(e.target.value)} />
          <Field label="Ends on (optional)" type="date" value={form.endsAt} onChange={(e) => set('endsAt')(e.target.value)} error={errors.endsAt} />
        </div>
        <div className="mb-4">
          <label htmlFor="terms" className="mb-1 block text-sm font-medium">Terms and conditions (optional)</label>
          <textarea id="terms" rows={3} maxLength={5000} value={form.terms} onChange={(e) => set('terms')(e.target.value)}
            className="w-full rounded-md border border-gray-300 px-3 py-2 text-sm" />
        </div>

        <section aria-label="Preview" className="mb-4 rounded-md border border-gray-200 bg-gray-50 p-3 text-sm">
          <p className="mb-2 font-medium">Preview</p>
          {built ? <p className="mb-2">{ruleSummary(built.earningRule)}. Reward target: {unit(built.type, built.rewardThreshold)}.</p>
            : <p className="mb-2 text-muted">Complete the form to preview.</p>}
          <Button type="button" variant="secondary" disabled={!built || previewMutation.isPending}
            onClick={() => { const r = validated(); if (r) previewMutation.mutate(r); }}>
            {previewMutation.isPending ? 'Calculating…' : 'Preview sample purchases'}
          </Button>
          {preview && (
            <ul className="mt-2" aria-label="Preview results">
              {preview.results.map((r) => (
                <li key={r.amount}>{formatMoney(r.amount)} → {r.award > 0 ? unit(preview.loyaltyType, r.award) : r.outcome === 'BELOW_MINIMUM' ? 'below the minimum' : 'nothing'}</li>
              ))}
            </ul>
          )}
        </section>

        <div className="flex gap-3">
          <Link to="/app/loyalty"><Button type="button" variant="secondary">Cancel</Button></Link>
          <Button type="submit" disabled={save.isPending}>{save.isPending ? 'Saving…' : existing?.everActivated ? 'Save as new version' : 'Save'}</Button>
        </div>
      </form>
    </Card>
  );
}
