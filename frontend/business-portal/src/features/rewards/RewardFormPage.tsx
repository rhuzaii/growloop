import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { type FormEvent, useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { Alert, Button, Card, Field, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import type { Reward, RewardRequest } from '../../lib/api/types';
import { buildRewardRequest, EMPTY_REWARD, fromReward, type RewardFormState } from './rewardForm';
import { REWARD_TYPES, requirementLabel, valueLabel } from './rewardFormat';

/**
 * Create a reward, or edit one: a draft in place, an activated reward as a new immutable version (R3). The loyalty type
 * always comes from the café's program; eligibility is decided by the server, never here.
 */
export function RewardFormPage() {
  const { rewardId } = useParams();
  const existing = useQuery({ queryKey: ['reward', rewardId], queryFn: () => api.reward(rewardId as string), enabled: !!rewardId });
  const programs = useQuery({ queryKey: ['loyalty-programs'], queryFn: api.loyaltyPrograms });
  if ((rewardId && existing.isPending) || programs.isPending) return <Spinner label="Loading…" />;
  if (rewardId && existing.isError) return <Alert>{errorMessage(existing.error)}</Alert>;
  if (programs.isError) return <Alert>{errorMessage(programs.error)}</Alert>;
  const program = programs.data.find((p) => p.everActivated) ?? programs.data[0];
  const loyaltyType = existing.data?.loyaltyType ?? program?.type;
  if (!loyaltyType) {
    return (
      <Card title="Create reward">
        <Alert kind="info">Create a loyalty program first. A reward costs stamps or points from that program.</Alert>
        <Link to="/app/loyalty/programs/new"><Button>Create loyalty program</Button></Link>
      </Card>
    );
  }
  return <RewardForm key={existing.data?.etag ?? 'new'} existing={existing.data} loyaltyType={loyaltyType} />;
}

function RewardForm({ existing, loyaltyType }: { existing: Reward | undefined; loyaltyType: 'STAMPS' | 'POINTS' }) {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [form, setForm] = useState<RewardFormState>(existing ? fromReward(existing) : EMPTY_REWARD);
  const [errors, setErrors] = useState<Partial<Record<keyof RewardFormState, string>>>({});
  const [problem, setProblem] = useState<string | null>(null);
  const set = (key: keyof RewardFormState) => (value: string) => setForm({ ...form, [key]: value });

  const save = useMutation({
    mutationFn: (request: RewardRequest) => existing ? api.updateReward(existing.rewardId, existing.etag, request) : api.createReward(request),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['rewards'] });
      void queryClient.invalidateQueries({ queryKey: ['reward'] });
      void navigate('/app/rewards');
    },
    onError: (e) => setProblem(errorMessage(e)),
  });

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const { request, errors: found } = buildRewardRequest(form, loyaltyType);
    setErrors(found);
    setProblem(null);
    if (request) save.mutate(request);
  }

  const built = buildRewardRequest(form, loyaltyType).request;
  const noun = loyaltyType === 'STAMPS' ? 'Stamps' : 'Points';
  return (
    <Card title={existing ? (existing.everActivated ? 'Change reward' : 'Edit draft reward') : 'Create reward'}>
      {existing?.everActivated && (
        <Alert kind="info">Saving creates version {existing.versionCount + 1}. Redemptions already made keep the version they used.</Alert>
      )}
      {problem && <Alert>{problem}</Alert>}
      <form onSubmit={submit} noValidate>
        <Field label="Reward name" value={form.name} maxLength={80} onChange={(e) => set('name')(e.target.value)} error={errors.name}
          placeholder="e.g. Free Cappuccino" />
        <Field label="Description (optional)" value={form.description} maxLength={500} onChange={(e) => set('description')(e.target.value)}
          error={errors.description} />
        <Field label="Category (optional)" value={form.category} maxLength={40} onChange={(e) => set('category')(e.target.value)} error={errors.category}
          placeholder="e.g. Drinks" />
        <div className="mb-4 text-sm">
          <label htmlFor="reward-type" className="mb-1 block font-medium">Reward type</label>
          <select id="reward-type" aria-describedby="reward-type-help" className="w-full rounded-md border border-gray-300 px-3 py-2" value={form.rewardType}
            onChange={(e) => setForm({ ...form, rewardType: e.target.value as RewardFormState['rewardType'], discountPercent: '', discountAmount: '' })}>
            {REWARD_TYPES.map((t) => <option key={t.value} value={t.value}>{t.label}</option>)}
          </select>
          <p id="reward-type-help" className="mt-1 text-xs text-muted">Staff give the item or apply the discount at the till; GrowLoop does not change prices.</p>
        </div>
        {form.rewardType === 'PERCENT_DISCOUNT' && (
          <Field label="Discount (%)" inputMode="numeric" value={form.discountPercent} onChange={(e) => set('discountPercent')(e.target.value)}
            error={errors.discountPercent} hint="1 to 100" />
        )}
        {form.rewardType === 'FIXED_DISCOUNT' && (
          <Field label="Discount (₹)" inputMode="decimal" value={form.discountAmount} onChange={(e) => set('discountAmount')(e.target.value)}
            error={errors.discountAmount} />
        )}
        <Field label={`${noun} needed`} inputMode="numeric" value={form.requiredBalance} onChange={(e) => set('requiredBalance')(e.target.value)}
          error={errors.requiredBalance} hint={`Unlocks when a customer reaches this; redeeming uses these ${noun.toLowerCase()}. Your program uses ${noun.toLowerCase()}.`} />
        <div className="grid gap-x-4 sm:grid-cols-2">
          <Field label="Limit per customer (optional)" inputMode="numeric" value={form.perCustomerLimit}
            onChange={(e) => set('perCustomerLimit')(e.target.value)} error={errors.perCustomerLimit} hint="Empty means no limit" />
          <Field label="Total limit (optional)" inputMode="numeric" value={form.totalLimit} onChange={(e) => set('totalLimit')(e.target.value)}
            error={errors.totalLimit} hint="Across all customers" />
        </div>
        <div className="grid gap-x-4 sm:grid-cols-2">
          <Field label="Available from (optional)" type="date" value={form.validFrom} onChange={(e) => set('validFrom')(e.target.value)} />
          <Field label="Last day (optional)" type="date" value={form.expiresAt} onChange={(e) => set('expiresAt')(e.target.value)} error={errors.expiresAt}
            hint="Ends at midnight India time" />
        </div>
        <div className="mb-4">
          <label htmlFor="instructions" className="mb-1 block text-sm font-medium">Redemption instructions (optional)</label>
          <textarea id="instructions" rows={2} maxLength={500} value={form.redemptionInstructions}
            onChange={(e) => set('redemptionInstructions')(e.target.value)} className="w-full rounded-md border border-gray-300 px-3 py-2 text-sm" />
          {errors.redemptionInstructions && <p className="mt-1 text-sm text-red-700">{errors.redemptionInstructions}</p>}
        </div>
        <section aria-label="Summary" className="mb-4 rounded-md border border-gray-200 bg-gray-50 p-3 text-sm">
          {built ? <p>{built.name}: {valueLabel(built)} for {requirementLabel(loyaltyType, built.requiredBalance)}.</p>
            : <p className="text-muted">Complete the form to see a summary.</p>}
        </section>
        <div className="flex gap-3">
          <Link to="/app/rewards"><Button type="button" variant="secondary">Cancel</Button></Link>
          <Button type="submit" disabled={save.isPending}>{save.isPending ? 'Saving…' : existing?.everActivated ? 'Save as new version' : 'Save'}</Button>
        </div>
      </form>
    </Card>
  );
}
