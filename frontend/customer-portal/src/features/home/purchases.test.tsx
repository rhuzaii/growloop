import { screen, waitFor } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { applyTokenResponse, clearSession } from '../../lib/auth/session';
import { rememberCafe } from '../../lib/cafes';
import { server } from '../../mocks/server';
import { API, renderAt, token } from '../../test/render';
import { pendingRetry } from './retryPolicy';

const B1 = '1c2d3e4f-5a6b-4c7d-8e9f-0a1b2c3d4e5f';
const B2 = '2c2d3e4f-5a6b-4c7d-8e9f-0a1b2c3d4e5f';

function profile(memberships: { businessId: string; membershipStatus?: string }[]) {
  return {
    customerId: 'c1', fullName: 'Rahul Sharma', mobileNumber: '+919876543210', email: null, dateOfBirth: null, registeredAt: '2026-11-28T10:02:00Z',
    memberships: memberships.map((m) => ({ membershipStatus: 'ACTIVE', joinedAt: '2026-11-28T10:02:00Z', ...m })),
  };
}

function purchases(businessId: string, items: unknown[]) {
  return { businessId, items, page: 0, size: 20, totalElements: items.length, totalPages: items.length ? 1 : 0 };
}

const latte = { purchaseId: 'p1', purchasedAt: '2026-11-28T10:15:00Z', description: 'Hazelnut latte', items: [], amount: '250.00', currency: 'INR', status: 'COMPLETED', cancelledAt: null };
const refunded = { ...latte, purchaseId: 'p2', description: 'Brownie', amount: '99.00', status: 'CANCELLED', cancelledAt: '2026-11-28T11:00:00Z' };

beforeEach(() => {
  applyTokenResponse(token() as never);
  pendingRetry.delayMs = 0;
  pendingRetry.attempts = 5;
});
afterEach(() => {
  clearSession();
  localStorage.clear();
});

describe('customer purchase history', () => {
  it('shows the customer’s purchases with amount, time and status', async () => {
    rememberCafe({ businessId: B1, name: 'Coffee House', joinSlug: 'coffee-house' });
    const urls: URL[] = [];
    server.use(
      http.get(`${API}/api/v1/customers/me`, () => HttpResponse.json(profile([{ businessId: B1 }]))),
      http.get(`${API}/api/v1/customers/me/purchases`, ({ request }) => {
        urls.push(new URL(request.url));
        return HttpResponse.json(purchases(B1, [latte, refunded]));
      }),
    );
    renderAt('/home/purchases');
    expect(await screen.findByText('₹250.00')).toBeInTheDocument();
    expect(screen.getByText('Hazelnut latte')).toBeInTheDocument();
    expect(screen.getByText('Cancelled')).toBeInTheDocument();
    expect(screen.getByRole('region', { name: 'Coffee House' })).toBeInTheDocument();
    expect(urls[0]?.searchParams.get('businessId')).toBe(B1);
    // Read-only: no way to record or cancel.
    expect(screen.queryByRole('button', { name: /cancel/i })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /record/i })).not.toBeInTheDocument();
  });

  it('lets a member of several cafés switch café', async () => {
    rememberCafe({ businessId: B1, name: 'Coffee House', joinSlug: 'coffee-house' });
    rememberCafe({ businessId: B2, name: 'Tea Room', joinSlug: 'tea-room' });
    server.use(
      http.get(`${API}/api/v1/customers/me`, () => HttpResponse.json(profile([{ businessId: B1 }, { businessId: B2 }]))),
      http.get(`${API}/api/v1/customers/me/purchases`, ({ request }) => {
        const id = new URL(request.url).searchParams.get('businessId') as string;
        return HttpResponse.json(purchases(id, id === B2 ? [refunded] : []));
      }),
    );
    renderAt(`/home/purchases?cafe=${B2}`);
    expect(await screen.findByText('Brownie')).toBeInTheDocument();
    expect(screen.getByLabelText('Café')).toHaveValue(B2);
  });

  it('shows an empty state', async () => {
    server.use(
      http.get(`${API}/api/v1/customers/me`, () => HttpResponse.json(profile([{ businessId: B1 }]))),
      http.get(`${API}/api/v1/customers/me/purchases`, () => HttpResponse.json(purchases(B1, []))),
    );
    renderAt('/home/purchases');
    expect(await screen.findByText(/No purchases yet/)).toBeInTheDocument();
  });

  it('treats a pending membership as loading and retries until it is ready', async () => {
    let calls = 0;
    server.use(
      http.get(`${API}/api/v1/customers/me`, () => HttpResponse.json(profile([{ businessId: B1 }]))),
      http.get(`${API}/api/v1/customers/me/purchases`, () => {
        calls += 1;
        return calls < 3
          ? HttpResponse.json({ type: 'about:blank', title: 'Pending', status: 409, code: 'CUSTOMER_LINK_PENDING', correlationId: 'c', retryable: true },
            { status: 409, headers: { 'Content-Type': 'application/problem+json' } })
          : HttpResponse.json(purchases(B1, [latte]));
      }),
    );
    renderAt('/home/purchases');
    expect(await screen.findByText('Hazelnut latte')).toBeInTheDocument();
    expect(calls).toBe(3);
  });

  it('explains a membership that stays pending', async () => {
    pendingRetry.attempts = 1;
    server.use(
      http.get(`${API}/api/v1/customers/me`, () => HttpResponse.json(profile([{ businessId: B1 }]))),
      http.get(`${API}/api/v1/customers/me/purchases`, () => HttpResponse.json(
        { type: 'about:blank', title: 'Pending', status: 409, code: 'CUSTOMER_LINK_PENDING', correlationId: 'c', retryable: true },
        { status: 409, headers: { 'Content-Type': 'application/problem+json' } })),
    );
    renderAt('/home/purchases');
    await waitFor(() => expect(screen.getByText(/still being set up/)).toBeInTheDocument());
  });

  it('links each café on the home page to its purchases', async () => {
    rememberCafe({ businessId: B1, name: 'Coffee House', joinSlug: 'coffee-house' });
    server.use(http.get(`${API}/api/v1/customers/me`, () => HttpResponse.json(profile([{ businessId: B1 }]))));
    renderAt('/home');
    expect(await screen.findByRole('link', { name: 'Your purchases' })).toHaveAttribute('href', `/home/purchases?cafe=${B1}`);
    expect(screen.getByRole('navigation', { name: 'Main' })).toHaveTextContent('Purchases');
  });
});
