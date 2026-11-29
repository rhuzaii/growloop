import { useMutation, useQuery } from '@tanstack/react-query';
import { type FormEvent, useEffect, useRef, useState } from 'react';
import { Alert, Button, Card, Field, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage, isApiError } from '../../lib/api/problem';
import type { VerifyResponse } from '../../lib/api/types';
import { formatDateTime, shortId } from '../../lib/format';
import { formatCodeInput, requirementLabel, valueLabel } from './rewardFormat';

type Outcome = { kind: 'redeemed'; at: string | null } | { kind: 'processing'; redemptionId: string };

/**
 * Staff redemption (ADR-009): step 1 checks the customer's code and returns a 2-minute proof bound to this staff member;
 * step 2 confirms. The Idempotency-Key is fixed per proof, so a repeated click replays instead of redeeming twice.
 * REDEEMED is shown only when the server confirms it; while the loyalty debit is pending (202) staff are told to wait.
 */
export function VerifyRedemptionPage() {
  const [code, setCode] = useState('');
  const [verified, setVerified] = useState<VerifyResponse | null>(null);
  const [outcome, setOutcome] = useState<Outcome | null>(null);
  const [problem, setProblem] = useState<string | null>(null);
  const [inputError, setInputError] = useState<string | undefined>();
  const redeemKey = useRef<string | null>(null);

  const verify = useMutation({
    mutationFn: (value: string) => api.verifyCode(value),
    onSuccess: (data) => { setVerified(data); setOutcome(null); setProblem(null); redeemKey.current = crypto.randomUUID(); },
    onError: (e) => { setVerified(null); setProblem(errorMessage(e)); },
  });
  const redeem = useMutation({
    mutationFn: (v: VerifyResponse) => api.redeem(redeemKey.current ?? crypto.randomUUID(), v.redemptionId, v.verificationToken),
    onSuccess: ({ data, status }) => {
      setProblem(null);
      setOutcome(status === 202 || data.status === 'REDEEMING' ? { kind: 'processing', redemptionId: data.redemptionId }
        : { kind: 'redeemed', at: data.redeemedAt });
    },
    onError: (e) => {
      setProblem(errorMessage(e));
      if (isApiError(e) && e.code !== 'IDEMPOTENCY_KEY_IN_PROGRESS') setVerified(null); // verify again before retrying
    },
  });

  function submit(e: FormEvent) {
    e.preventDefault();
    if (code.replace('-', '').length !== 8) {
      setInputError('Enter the 8-character code, for example 7K3M-Q9TX.');
      return;
    }
    setInputError(undefined);
    verify.mutate(code);
  }

  function reset() {
    setCode('');
    setVerified(null);
    setOutcome(null);
    setProblem(null);
    redeemKey.current = null;
  }

  return (
    <Card title="Redeem a reward">
      {problem && <Alert>{problem}</Alert>}
      {!verified && !outcome && (
        <form onSubmit={submit} noValidate aria-label="Check code">
          <p className="mb-3 text-sm text-muted">Ask the customer for the code on their phone, then check it before giving the reward.</p>
          <Field label="Redemption code" value={code} autoComplete="off" autoCapitalize="characters" spellCheck={false} maxLength={9}
            placeholder="XXXX-XXXX" error={inputError}
            onChange={(e) => setCode(formatCodeInput(e.target.value))} />
          <Button type="submit" disabled={verify.isPending}>{verify.isPending ? 'Checking…' : 'Check code'}</Button>
        </form>
      )}
      {verified && !outcome && (
        <Verified data={verified} pending={redeem.isPending} onConfirm={() => redeem.mutate(verified)} onCancel={reset}
          onExpired={() => { setVerified(null); setProblem('The check expired. Check the code again.'); }} />
      )}
      {outcome?.kind === 'redeemed' && (
        <div role="status">
          <Alert kind="success">Redeemed{outcome.at ? ` at ${formatDateTime(outcome.at)}` : ''}. You can now give the reward to the customer.</Alert>
          <Button onClick={reset}>Redeem another code</Button>
        </div>
      )}
      {outcome?.kind === 'processing' && <Processing redemptionId={outcome.redemptionId} onDone={(at) => setOutcome({ kind: 'redeemed', at })} onReset={reset} />}
    </Card>
  );
}

function Verified({ data, pending, onConfirm, onCancel, onExpired }: {
  data: VerifyResponse; pending: boolean; onConfirm: () => void; onCancel: () => void; onExpired: () => void;
}) {
  const customer = useQuery({ queryKey: ['customer', data.customerId], queryFn: () => api.customer(data.customerId) });
  const remaining = useCountdown(data.verificationExpiresAt);
  useEffect(() => {
    if (remaining === 0) onExpired();
  }, [remaining, onExpired]);
  const r = data.reward;
  return (
    <section aria-label="Code checked">
      <Alert kind="info">Code is valid. Confirm that this is the right customer and reward.</Alert>
      <dl className="mb-4 grid grid-cols-1 gap-3 text-sm sm:grid-cols-2">
        <div><dt className="text-muted">Customer</dt><dd className="font-medium">{customer.data?.fullName ?? (customer.isPending ? 'Loading…' : `Customer ${shortId(data.customerId)}`)}</dd></div>
        <div><dt className="text-muted">Reward</dt><dd className="font-medium">{r.name}</dd></div>
        <div><dt className="text-muted">Give</dt><dd>{valueLabel(r)}</dd></div>
        <div><dt className="text-muted">Uses</dt><dd>{requirementLabel(r.loyaltyType, r.requiredBalance)}</dd></div>
        {r.description && <div className="sm:col-span-2"><dt className="text-muted">Description</dt><dd>{r.description}</dd></div>}
      </dl>
      <p className="mb-3 text-sm text-muted" aria-live="polite">Confirm within {remaining} seconds.</p>
      <div className="flex gap-2">
        <Button variant="secondary" disabled={pending} onClick={onCancel}>Cancel</Button>
        <Button disabled={pending || remaining === 0} onClick={onConfirm}>{pending ? 'Redeeming…' : 'Confirm redemption'}</Button>
      </div>
    </section>
  );
}

function Processing({ redemptionId, onDone, onReset }: { redemptionId: string; onDone: (at: string | null) => void; onReset: () => void }) {
  const status = useQuery({ queryKey: ['redemption', redemptionId], queryFn: () => api.redemption(redemptionId), refetchInterval: 2000 });
  useEffect(() => {
    if (status.data?.status === 'REDEEMED') onDone(status.data.redeemedAt);
  }, [status.data, onDone]);
  if (status.data?.status === 'NEEDS_REVIEW') {
    return (
      <div role="status">
        <Alert>This redemption could not be completed and has been flagged for review. Do not give the reward. Reference: {shortId(redemptionId)}</Alert>
        <Button variant="secondary" onClick={onReset}>Back</Button>
      </div>
    );
  }
  return (
    <div role="status">
      <Alert kind="info">Redemption processing. Do not hand over the reward yet; this usually takes a few seconds.</Alert>
      <Spinner label="Waiting for confirmation…" />
    </div>
  );
}

function useCountdown(until: string): number {
  const seconds = () => Math.max(0, Math.ceil((new Date(until).getTime() - Date.now()) / 1000));
  const [left, setLeft] = useState(seconds);
  useEffect(() => {
    const id = setInterval(() => setLeft(seconds()), 1000);
    return () => clearInterval(id);
  });
  return left;
}
