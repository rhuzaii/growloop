import { useNavigate } from 'react-router';
import { PhoneOtp } from '../../components/PhoneOtp';

/** Returning customers sign in with the same mobile OTP (one identity per number, ADR-003). */
export function LoginPage() {
  const navigate = useNavigate();
  return (
    <section aria-labelledby="login-title">
      <h2 id="login-title" className="mb-2 text-2xl font-semibold">Sign in</h2>
      <p className="mb-6 text-sm text-muted">New here? Scan the QR code at your café to join.</p>
      <PhoneOtp onVerified={() => navigate('/home', { replace: true })} />
    </section>
  );
}
