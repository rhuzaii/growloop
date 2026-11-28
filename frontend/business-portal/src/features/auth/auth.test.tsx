import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, it } from 'vitest';
import { clearSession } from '../../lib/auth/session';
import { server } from '../../mocks/server';
import { API, renderAt, token } from '../../test/render';

afterEach(() => clearSession());

const business = { businessId: 'b1', businessCode: 'CAF-10001', name: 'Coffee House', joinSlug: 'coffee-house', status: 'ACTIVE', version: 1 };

function dashboardHandlers() {
  return [
    http.get(`${API}/api/v1/businesses/me`, () => HttpResponse.json(business, { headers: { ETag: '"1"' } })),
    http.get(`${API}/api/v1/businesses/me/qr`, () => HttpResponse.json({ joinUrl: 'http://localhost:5174/join/coffee-house' })),
  ];
}

async function fillRegistration() {
  const user = userEvent.setup();
  await user.type(screen.getByLabelText('Your name'), 'Asha');
  await user.type(screen.getByLabelText('Email'), 'owner@example.com');
  await user.type(screen.getByLabelText('Password'), 'correct-horse-battery');
  await user.type(screen.getByLabelText('Confirm password'), 'correct-horse-battery');
  await user.type(screen.getByLabelText('Café name'), 'Coffee House');
  await user.click(screen.getByRole('button', { name: 'Create café' }));
}

describe('owner registration', () => {
  it('registers, signs in and lands on the dashboard', async () => {
    const keys: (string | null)[] = [];
    server.use(
      http.post(`${API}/api/v1/auth/owner-registrations`, () => HttpResponse.json({ registrationTicket: 'rt_x', expiresAt: '2030-01-01T00:00:00Z' }, { status: 201 })),
      http.post(`${API}/api/v1/businesses/register`, ({ request }) => {
        keys.push(request.headers.get('Idempotency-Key'));
        return HttpResponse.json({ registrationId: 'r1', status: 'COMPLETED', businessId: 'b1', failureCode: null }, { status: 201 });
      }),
      http.post(`${API}/api/v1/auth/login`, () => HttpResponse.json(token())),
      ...dashboardHandlers(),
    );
    const router = renderAt('/register');
    await fillRegistration();
    await waitFor(() => expect(router.state.location.pathname).toBe('/app'));
    expect(await screen.findByText('http://localhost:5174/join/coffee-house')).toBeInTheDocument();
    expect(screen.getByAltText('QR code for the customer join link')).toBeInTheDocument();
    expect(keys[0]).toMatch(/^[0-9a-f-]{36}$/);
  });

  it('shows a failed registration and allows starting again', async () => {
    server.use(
      http.post(`${API}/api/v1/auth/owner-registrations`, () => HttpResponse.json({ registrationTicket: 'rt_x', expiresAt: '2030-01-01T00:00:00Z' }, { status: 201 })),
      http.post(`${API}/api/v1/businesses/register`, () => HttpResponse.json(
        { type: 'about:blank', title: 'Registration failed', status: 422, code: 'REGISTRATION_TICKET_INVALID', correlationId: 'c',
          detail: 'The registration ticket is invalid, expired or already used. Start again.' },
        { status: 422, headers: { 'Content-Type': 'application/problem+json' } })),
    );
    renderAt('/register');
    await fillRegistration();
    expect(await screen.findByRole('alert')).toHaveTextContent('Start again');
    expect(screen.getByRole('button', { name: 'Create café' })).toBeEnabled();
  });
});

describe('sign in', () => {
  it('sends multi-café staff to business selection', async () => {
    server.use(http.post(`${API}/api/v1/auth/login`, () => HttpResponse.json(token({
      activeBusinessId: null, role: null, requiresBusinessSelection: true,
      memberships: [{ businessId: 'b1', businessLabel: 'Coffee House', role: 'STAFF' }, { businessId: 'b2', businessLabel: 'Bean Bar', role: 'MANAGER' }],
    }))));
    const router = renderAt('/login');
    const user = userEvent.setup();
    await user.type(screen.getByLabelText('Email'), 'staff@example.com');
    await user.type(screen.getByLabelText('Password'), 'correct-horse-battery');
    await user.click(screen.getByRole('button', { name: 'Sign in' }));
    await waitFor(() => expect(router.state.location.pathname).toBe('/select-business'));
    expect(screen.getByRole('button', { name: 'Open Bean Bar' })).toBeInTheDocument();
  });

  it('explains an incomplete registration', async () => {
    server.use(http.post(`${API}/api/v1/auth/login`, () => HttpResponse.json(
      { type: 'about:blank', title: 'Registration incomplete', status: 403, code: 'REGISTRATION_INCOMPLETE', correlationId: 'c' },
      { status: 403, headers: { 'Content-Type': 'application/problem+json' } })));
    renderAt('/login');
    const user = userEvent.setup();
    await user.type(screen.getByLabelText('Email'), 'owner@example.com');
    await user.type(screen.getByLabelText('Password'), 'x');
    await user.click(screen.getByRole('button', { name: 'Sign in' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('has not completed yet');
  });

  it('protects the dashboard', async () => {
    const router = renderAt('/app');
    await waitFor(() => expect(router.state.location.pathname).toBe('/login'));
  });

  it('renders a not-found page for unknown routes', async () => {
    renderAt('/nope');
    expect(await screen.findByRole('heading', { name: 'Page not found' })).toBeInTheDocument();
  });
});
