import { useQuery } from '@tanstack/react-query';
import { type FormEvent, useState } from 'react';
import { useNavigate, useParams } from 'react-router';
import { PhoneOtp } from '../../components/PhoneOtp';
import { Alert, Button, Field, Spinner } from '../../components/ui';
import { rememberCafe } from '../../lib/cafes';
import { api, TERMS_VERSION } from '../../lib/api/endpoints';
import { errorMessage, isApiError } from '../../lib/api/problem';
import type { CustomerProfile, PublicBusiness } from '../../lib/api/types';
import { useSession } from '../../lib/auth/session';

type Stage = 'welcome' | 'verify' | 'checking' | 'details';

/**
 * QR onboarding (PRD 6.1, ADR-003): the QR identifies the café only. The customer proves the mobile number (OTP),
 * then joins: new customers create their profile; existing customers join with their profile. Already-members go home.
 */
export function JoinPage() {
  const { slug = '' } = useParams();
  const navigate = useNavigate();
  const session = useSession();
  const cafe = useQuery({ queryKey: ['cafe', slug], queryFn: () => api.publicBusiness(slug), retry: false });
  const [stage, setStage] = useState<Stage>('welcome');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function join(business: PublicBusiness, details: { fullName: string; email: string | null; dateOfBirth: string | null; marketingConsent: boolean }) {
    setBusy(true);
    setError(null);
    try {
      await api.register({ joinSlug: business.joinSlug, termsAccepted: true, termsVersion: TERMS_VERSION, ...details });
      rememberCafe({ businessId: business.businessId, name: business.name, joinSlug: business.joinSlug });
      navigate('/home', { replace: true });
    } catch (e) {
      setError(isApiError(e) && e.retryable ? 'We could not reach the café right now. Please try again.' : errorMessage(e));
    } finally {
      setBusy(false);
    }
  }

  async function afterVerified(business: PublicBusiness) {
    setStage('checking');
    let profile: CustomerProfile | null = null;
    try {
      profile = await api.me();
    } catch (e) {
      if (!(isApiError(e) && e.code === 'CUSTOMER_PROFILE_NOT_FOUND')) {
        setError(errorMessage(e));
        setStage('verify');
        return;
      }
    }
    if (!profile) {
      setStage('details');
      return;
    }
    if (profile.memberships.some((m) => m.businessId === business.businessId)) {
      rememberCafe({ businessId: business.businessId, name: business.name, joinSlug: business.joinSlug });
      navigate('/home', { replace: true });
      return;
    }
    await join(business, { fullName: profile.fullName, email: profile.email ?? null, dateOfBirth: profile.dateOfBirth ?? null, marketingConsent: false });
  }

  if (cafe.isPending) return <Spinner label="Finding the café…" />;
  if (cafe.isError) {
    return <Alert>{isApiError(cafe.error) && cafe.error.status === 404 ? 'This join link is not valid. Ask the café for its current QR code.' : errorMessage(cafe.error)}</Alert>;
  }
  const business = cafe.data;

  function submitDetails(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    if (form.get('terms') !== 'on') {
      setError('Please accept the terms to join.');
      return;
    }
    void join(business, {
      fullName: String(form.get('fullName') ?? '').trim(),
      email: String(form.get('email') ?? '').trim() || null,
      dateOfBirth: String(form.get('dateOfBirth') ?? '') || null,
      marketingConsent: form.get('marketing') === 'on',
    });
  }

  return (
    <section aria-labelledby="join-title">
      <p className="text-sm font-semibold text-brand-700">Loyalty programme</p>
      <h2 id="join-title" className="mb-6 text-2xl font-semibold">{business.name}</h2>
      {error && <Alert>{error}</Alert>}
      {stage === 'welcome' && (
        <>
          <p className="mb-6 text-muted">Join to collect rewards every time you visit. No app needed.</p>
          <Button className="w-full" onClick={() => (session.status === 'authenticated' ? void afterVerified(business) : setStage('verify'))}>
            Join with your mobile number
          </Button>
        </>
      )}
      {stage === 'verify' && <PhoneOtp onVerified={() => void afterVerified(business)} />}
      {stage === 'checking' && <Spinner label="Joining…" />}
      {stage === 'details' && (
        <form onSubmit={submitDetails}>
          <Field label="Full name" name="fullName" autoComplete="name" required maxLength={120} />
          <Field label="Email (optional)" name="email" type="email" autoComplete="email" maxLength={254} />
          <Field label="Date of birth (optional)" name="dateOfBirth" type="date" max={new Date().toISOString().slice(0, 10)} />
          <label className="mb-3 flex items-start gap-2 text-sm">
            <input type="checkbox" name="terms" required className="mt-1" />
            <span>I accept the terms of the {business.name} loyalty programme.</span>
          </label>
          <label className="mb-6 flex items-start gap-2 text-sm">
            <input type="checkbox" name="marketing" className="mt-1" />
            <span>Send me offers and news (optional — you can change this any time).</span>
          </label>
          <Button type="submit" className="w-full" disabled={busy}>{busy ? 'Joining…' : 'Join'}</Button>
        </form>
      )}
    </section>
  );
}
