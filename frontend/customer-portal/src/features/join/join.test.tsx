import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, it } from 'vitest';
import { clearSession } from '../../lib/auth/session';
import { server } from '../../mocks/server';
import { API, renderAt, token } from '../../test/render';

afterEach(() => {
  clearSession();
  localStorage.clear();
});

const cafe = { businessId: 'b1', name: 'Coffee House', logoUrl: null, joinSlug: 'coffee-house', status: 'ACTIVE' };
const problem = (status: number, code: string) =>
  HttpResponse.json({ type: 'about:blank', title: code, status, code, correlationId: 'c' }, { status, headers: { 'Content-Type': 'application/problem+json' } });

function otpHandlers(seen: { mobile?: string } = {}) {
  return [
    // Home shows each café's loyalty card (Phase 4); these join tests do not need a program.
    http.get(`${API}/api/v1/loyalty/me`, () => problem(404, 'NO_LOYALTY_PROGRAM')),
    http.get(`${API}/api/v1/businesses/public/coffee-house`, () => HttpResponse.json(cafe)),
    http.post(`${API}/api/v1/auth/customer/otp/request`, async ({ request }) => {
      seen.mobile = ((await request.json()) as { mobileNumber: string }).mobileNumber;
      return HttpResponse.json({ otpRequestId: 'r1', expiresAt: '2030-01-01T00:00:00Z', resendAvailableAt: '2030-01-01T00:00:00Z' }, { status: 202 });
    }),
    http.post(`${API}/api/v1/auth/customer/otp/verify`, async ({ request }) => {
      const body = (await request.json()) as { otp: string };
      return body.otp === '123456' ? HttpResponse.json(token()) : problem(400, 'OTP_INVALID');
    }),
  ];
}

async function verifyPhone(code = '123456') {
  const user = userEvent.setup();
  await user.click(await screen.findByRole('button', { name: 'Join with your mobile number' }));
  await user.type(screen.getByLabelText('Mobile number'), '98765 43210');
  await user.click(screen.getByRole('button', { name: 'Send code' }));
  await user.type(await screen.findByLabelText('Verification code'), code);
  await user.click(screen.getByRole('button', { name: 'Verify' }));
  return user;
}

describe('QR join', () => {
  it('lets a new customer verify, create a profile and land on home', async () => {
    const seen: { mobile?: string } = {};
    let registered: Record<string, unknown> | undefined;
    let joined = false;
    server.use(
      ...otpHandlers(seen),
      http.get(`${API}/api/v1/customers/me`, () => joined
        ? HttpResponse.json({ customerId: 'c1', fullName: 'Rahul Sharma', mobileNumber: '+919876543210', email: null, dateOfBirth: null,
            registeredAt: '2026-11-28T10:00:00Z', memberships: [{ businessId: 'b1', membershipStatus: 'ACTIVE', joinedAt: '2026-11-28T10:00:00Z' }] })
        : problem(404, 'CUSTOMER_PROFILE_NOT_FOUND')),
      http.post(`${API}/api/v1/customers/register`, async ({ request }) => {
        registered = (await request.json()) as Record<string, unknown>;
        joined = true;
        return HttpResponse.json({ customerId: 'c1', businessId: 'b1', fullName: 'Rahul Sharma', membershipStatus: 'ACTIVE' }, { status: 201 });
      }),
    );
    const router = renderAt('/join/coffee-house');
    expect(await screen.findByRole('heading', { name: 'Coffee House' })).toBeInTheDocument();
    const user = await verifyPhone();
    expect(seen.mobile).toBe('+919876543210');
    await user.type(await screen.findByLabelText('Full name'), 'Rahul Sharma');
    await user.click(screen.getByRole('checkbox', { name: /accept the terms/ }));
    await user.click(screen.getByRole('button', { name: 'Join' }));
    await waitFor(() => expect(router.state.location.pathname).toBe('/home'));
    expect(registered).toMatchObject({ joinSlug: 'coffee-house', termsAccepted: true, termsVersion: '2026-11', marketingConsent: false });
    expect(registered).not.toHaveProperty('mobileNumber');
    await waitFor(() => expect(screen.getByText('Coffee House')).toBeInTheDocument());
  });

  it('joins an existing customer to another café without asking for details again', async () => {
    let registered = false;
    server.use(
      ...otpHandlers(),
      http.get(`${API}/api/v1/customers/me`, () => HttpResponse.json({ customerId: 'c1', fullName: 'Rahul Sharma', mobileNumber: '+919876543210',
        email: null, dateOfBirth: null, registeredAt: '2026-11-28T10:00:00Z',
        memberships: [{ businessId: 'other', membershipStatus: 'ACTIVE', joinedAt: '2026-11-28T10:00:00Z' }] })),
      http.post(`${API}/api/v1/customers/register`, () => {
        registered = true;
        return HttpResponse.json({ customerId: 'c1', businessId: 'b1', fullName: 'Rahul Sharma', membershipStatus: 'ACTIVE' }, { status: 201 });
      }),
    );
    const router = renderAt('/join/coffee-house');
    await verifyPhone();
    await waitFor(() => expect(router.state.location.pathname).toBe('/home'));
    expect(registered).toBe(true);
  });

  it('explains an invalid join link', async () => {
    server.use(http.get(`${API}/api/v1/businesses/public/old-link`, () => problem(404, 'BUSINESS_NOT_FOUND')));
    renderAt('/join/old-link');
    expect(await screen.findByRole('alert')).toHaveTextContent('This join link is not valid');
  });

  it('rejects a wrong code with a clear message', async () => {
    server.use(...otpHandlers());
    renderAt('/join/coffee-house');
    await verifyPhone('000000');
    expect(await screen.findByRole('alert')).toHaveTextContent('not valid or has expired');
  });

  it('protects home', async () => {
    const router = renderAt('/home');
    await waitFor(() => expect(router.state.location.pathname).toBe('/login'));
  });
});
