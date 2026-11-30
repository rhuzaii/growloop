import { type FormEvent, useState } from 'react';
import { api } from '../lib/api/endpoints';
import { errorMessage, isApiError } from '../lib/api/problem';
import { applyTokenResponse } from '../lib/auth/session';
import { maskMobile, toE164 } from '../lib/phone';
import { Alert, Button, Field } from './ui';

/**
 * Mobile number → 6-digit code (ADR-003). Calls onVerified once the customer session exists.
 * With {@code mobile} the number is fixed (signing in again as the same customer, ADR-012): there is no number to type,
 * only "Send code", and the code goes to that customer's own number.
 */
export function PhoneOtp({ onVerified, mobile: fixedMobile }: { onVerified: () => void; mobile?: string }) {
  const [stage, setStage] = useState<'phone' | 'code'>('phone');
  const [mobile, setMobile] = useState(fixedMobile ?? '');
  const [requestId, setRequestId] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function sendCode(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const number = fixedMobile ?? toE164(String(new FormData(event.currentTarget).get('mobile') ?? ''));
    if (!number) {
      setError('Enter a valid 10-digit mobile number.');
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const response = await api.requestOtp(number);
      setMobile(number);
      setRequestId(response.otpRequestId);
      setStage('code');
    } catch (e) {
      setError(isApiError(e) && e.status === 429 ? 'Too many attempts. Please wait a minute and try again.' : errorMessage(e));
    } finally {
      setBusy(false);
    }
  }

  async function verify(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setBusy(true);
    setError(null);
    try {
      applyTokenResponse(await api.verifyOtp({ otpRequestId: requestId, mobileNumber: mobile,
        otp: String(new FormData(event.currentTarget).get('otp') ?? '').trim() }));
      onVerified();
    } catch (e) {
      setError(isApiError(e) && e.code === 'OTP_INVALID' ? 'That code is not valid or has expired.' : errorMessage(e));
    } finally {
      setBusy(false);
    }
  }

  return (
    <div>
      {error && <Alert>{error}</Alert>}
      {stage === 'phone' ? (
        <form onSubmit={sendCode}>
          {fixedMobile ? (
            <p className="mb-3 text-sm text-muted">We will send a 6-digit code to {maskMobile(fixedMobile)}.</p>
          ) : (
            <Field label="Mobile number" name="mobile" type="tel" inputMode="tel" autoComplete="tel" required placeholder="98765 43210" />
          )}
          <Button type="submit" className="w-full" disabled={busy} autoFocus={Boolean(fixedMobile)}>{busy ? 'Sending…' : 'Send code'}</Button>
        </form>
      ) : (
        <form onSubmit={verify}>
          <p className="mb-3 text-sm text-muted">Enter the 6-digit code sent to {fixedMobile ? maskMobile(mobile) : mobile}.</p>
          <Field label="Verification code" name="otp" inputMode="numeric" autoComplete="one-time-code" pattern="[0-9]{6}" maxLength={6} required
            autoFocus={Boolean(fixedMobile)} />
          <Button type="submit" className="w-full" disabled={busy}>{busy ? 'Verifying…' : 'Verify'}</Button>
          {!fixedMobile && (
            <button type="button" className="mt-3 w-full text-sm text-brand-700 underline" onClick={() => setStage('phone')}>Use a different number</button>
          )}
        </form>
      )}
    </div>
  );
}
