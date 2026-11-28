import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { applyTokenResponse, clearSession } from '../../lib/auth/session';
import { server } from '../../mocks/server';
import { API, renderAt, token } from '../../test/render';
import { linkRetry } from './retryPolicy';

const ME = 'a1b2c3d4-0000-4000-8000-000000000001';
const STAFF_USER = 'a1b2c3d4-0000-4000-8000-000000000002';
const CUSTOMER = '0b9a7f43-2c1d-4e8a-b6f5-7d3e2a1c9b08';
const PURCHASE = '9d8c7b6a-5f4e-4d3c-8b2a-190817263544';

/** A syntactically valid (unsigned) JWT so the portal can show "You"; the portal never trusts it for authorization. */
function jwt(sub: string) {
  const b64 = (o: object) => btoa(JSON.stringify(o)).replace(/=+$/, '');
  return `${b64({ alg: 'none' })}.${b64({ sub })}.sig`;
}

function signIn(role: 'OWNER' | 'MANAGER' | 'STAFF') {
  applyTokenResponse(token({ role, accessToken: jwt(ME), memberships: [{ businessId: 'b1', businessLabel: 'Coffee House', role }] }) as never);
}

const fullCustomer = {
  view: 'FULL', customerId: CUSTOMER, fullName: 'Rahul Sharma', mobileNumber: '+919876543210', email: null, dateOfBirth: null,
  registeredAt: '2026-11-28T10:02:00Z', membershipStatus: 'ACTIVE', marketingConsent: false,
  totalPurchases: null, lastPurchaseAt: null, loyaltyType: null, loyaltyBalance: null,
};
const limitedCustomer = {
  view: 'LIMITED', customerId: CUSTOMER, fullName: 'Rahul Sharma', mobileNumberMasked: '*********3210', registeredAt: '2026-11-28T10:02:00Z',
  totalPurchases: null, lastPurchaseAt: null, loyaltyType: null, loyaltyBalance: null,
};

function purchase(overrides: Record<string, unknown> = {}) {
  return {
    purchaseId: PURCHASE, customerId: CUSTOMER, businessId: 'b1', amount: '250.00', currency: 'INR', description: 'Cappuccino and brownie',
    items: [], status: 'COMPLETED', purchasedAt: '2026-11-28T10:15:00Z', recordedBy: STAFF_USER, cancelledAt: null, cancelledBy: null,
    cancelReasonCode: null, cancelNote: null, ...overrides,
  };
}

const page = (items: unknown[]) => ({ items, page: 0, size: 20, totalElements: items.length, totalPages: items.length ? 1 : 0 });
const problem = (status: number, code: string, detail: string, retryable = false) =>
  HttpResponse.json({ type: 'about:blank', title: code, status, code, detail, correlationId: 'c', retryable },
    { status, headers: { 'Content-Type': 'application/problem+json' } });

function common(customer = fullCustomer) {
  return [
    http.get(`${API}/api/v1/businesses/me`, () => HttpResponse.json({ businessId: 'b1', name: 'Coffee House' }, { headers: { ETag: '"1"' } })),
    http.get(`${API}/api/v1/staff`, () => HttpResponse.json(page([{ staffId: 's1', userId: STAFF_USER, displayName: 'Ravi K', email: 'r@x.com', role: 'STAFF', status: 'ACTIVE', rolePending: null, version: 1 }]))),
    http.get(`${API}/api/v1/customers`, () => HttpResponse.json(page([customer]))),
    http.get(`${API}/api/v1/customers/${CUSTOMER}`, () => HttpResponse.json(customer)),
  ];
}

beforeEach(() => {
  linkRetry.attempts = 5;
  linkRetry.delayMs = 0;
});
afterEach(() => clearSession());

async function chooseCustomer(user: ReturnType<typeof userEvent.setup>) {
  await user.type(screen.getByLabelText('Find customer'), 'Rah');
  await user.click(await screen.findByRole('button', { name: /Rahul Sharma/ }));
}

describe('record purchase', () => {
  it('searches a customer, reviews and records the purchase with one idempotency key', async () => {
    signIn('STAFF');
    const posts: { key: string | null; body: unknown }[] = [];
    server.use(...common(limitedCustomer as never), http.post(`${API}/api/v1/purchases`, async ({ request }) => {
      posts.push({ key: request.headers.get('Idempotency-Key'), body: await request.json() });
      return HttpResponse.json(purchase({ amount: '180.50', description: 'Cold coffee' }), { status: 201 });
    }));
    const user = userEvent.setup();
    renderAt('/app/purchases/new');
    await chooseCustomer(user);
    expect(screen.getByText('*********3210')).toBeInTheDocument();
    await user.type(screen.getByLabelText('Amount (₹)'), '180.50');
    await user.type(screen.getByLabelText('Description'), 'Cold coffee');
    await user.click(screen.getByRole('button', { name: 'Review' }));
    expect(await screen.findByText('Review purchase')).toBeInTheDocument();
    expect(screen.getByText('₹180.50')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Confirm and record' }));
    expect(await screen.findByText('Purchase recorded')).toBeInTheDocument();
    expect(posts).toHaveLength(1);
    expect(posts[0]?.key).toMatch(/^[0-9a-f-]{36}$/);
    expect(posts[0]?.body).toEqual({ customerId: CUSTOMER, currency: 'INR', amount: '180.50', description: 'Cold coffee' });
  });

  it('retries a pending customer with the SAME key and succeeds', async () => {
    signIn('STAFF');
    const keys: (string | null)[] = [];
    server.use(...common(), http.post(`${API}/api/v1/purchases`, ({ request }) => {
      keys.push(request.headers.get('Idempotency-Key'));
      return keys.length < 3
        ? problem(409, 'CUSTOMER_LINK_PENDING', 'The customer is not yet available in this café.', true)
        : HttpResponse.json(purchase(), { status: 201 });
    }));
    const user = userEvent.setup();
    renderAt('/app/purchases/new');
    await chooseCustomer(user);
    await user.type(screen.getByLabelText('Amount (₹)'), '250');
    await user.type(screen.getByLabelText('Description'), 'Latte');
    await user.click(screen.getByRole('button', { name: 'Review' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm and record' }));
    expect(await screen.findByText('Purchase recorded')).toBeInTheDocument();
    expect(keys).toHaveLength(3);
    expect(new Set(keys).size).toBe(1);
  });

  it('explains when the customer never appears in this café', async () => {
    signIn('OWNER');
    linkRetry.attempts = 2;
    server.use(...common(), http.post(`${API}/api/v1/purchases`, () => problem(409, 'CUSTOMER_LINK_PENDING', 'pending', true)));
    const user = userEvent.setup();
    renderAt('/app/purchases/new');
    await chooseCustomer(user);
    await user.type(screen.getByLabelText('Amount (₹)'), '10');
    await user.type(screen.getByLabelText('Description'), 'Tea');
    await user.click(screen.getByRole('button', { name: 'Review' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm and record' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Customer not found in this café');
  });

  it('checks amounts and item totals before review and shows server errors', async () => {
    signIn('OWNER');
    server.use(...common(), http.post(`${API}/api/v1/purchases`, () => problem(422, 'AMOUNT_TOO_LARGE', 'The amount exceeds the maximum of 1000000.00 INR.')));
    const user = userEvent.setup();
    renderAt('/app/purchases/new');
    await chooseCustomer(user);
    await user.type(screen.getByLabelText('Amount (₹)'), '10.555');
    expect(screen.getByText('Use digits with at most two decimal places.')).toBeInTheDocument();
    await user.clear(screen.getByLabelText('Amount (₹)'));
    await user.type(screen.getByLabelText('Amount (₹)'), '250');
    await user.click(screen.getByRole('button', { name: 'Review' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Add a short description or at least one item');
    await user.click(screen.getByRole('button', { name: 'Add item' }));
    await user.type(screen.getByLabelText('Item 1 name'), 'Cappuccino');
    await user.type(screen.getByLabelText('Item 1 unit price'), '150');
    await user.click(screen.getByRole('button', { name: 'Review' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('The items add up to ₹150.00, but the amount is ₹250.00');
    await user.clear(screen.getByLabelText('Amount (₹)'));
    await user.type(screen.getByLabelText('Amount (₹)'), '2000000');
    await user.clear(screen.getByLabelText('Item 1 unit price'));
    await user.type(screen.getByLabelText('Item 1 unit price'), '2000000');
    await user.click(screen.getByRole('button', { name: 'Review' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm and record' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('exceeds the maximum');
  });
});

describe('purchase history', () => {
  it('lists purchases with customer names, statuses and who recorded them', async () => {
    signIn('OWNER');
    server.use(...common(), http.get(`${API}/api/v1/purchases`, () => HttpResponse.json(page([
      purchase(), purchase({ purchaseId: '11111111-2222-4333-8444-555555555555', status: 'CANCELLED', amount: '99.00', recordedBy: ME }),
    ]))));
    renderAt('/app/purchases');
    const table = await screen.findByRole('table');
    await waitFor(() => expect(within(table).getAllByText('Rahul Sharma')).toHaveLength(2));
    expect(within(table).getByText('₹250.00')).toBeInTheDocument();
    expect(within(table).getByText('Cancelled')).toBeInTheDocument();
    expect(within(table).getByText('Ravi K')).toBeInTheDocument();
    expect(within(table).getByText('You')).toBeInTheDocument();
    expect(screen.queryByText(/today's purchases/)).not.toBeInTheDocument();
  });

  it('sends filters to the server and shows the empty state', async () => {
    signIn('MANAGER');
    const urls: URL[] = [];
    server.use(...common(), http.get(`${API}/api/v1/purchases`, ({ request }) => {
      urls.push(new URL(request.url));
      return HttpResponse.json(page([]));
    }));
    const user = userEvent.setup();
    renderAt('/app/purchases');
    expect(await screen.findByText('No purchases match these filters.')).toBeInTheDocument();
    await user.selectOptions(screen.getByLabelText('Status'), 'CANCELLED');
    await user.type(screen.getByLabelText('From date'), '2026-11-01');
    await waitFor(() => {
      const last = urls.at(-1);
      expect(last?.searchParams.get('status')).toBe('CANCELLED');
      expect(last?.searchParams.get('from')).toBe('2026-10-31T18:30:00.000Z');
    });
    expect(urls.every((u) => !u.searchParams.has('businessId'))).toBe(true);
  });

  it('tells staff they see today only and hides date filters', async () => {
    signIn('STAFF');
    server.use(...common(limitedCustomer as never), http.get(`${API}/api/v1/purchases`, () => HttpResponse.json(page([purchase()]))));
    renderAt('/app/purchases');
    expect(await screen.findByText(/You are seeing today's purchases/)).toBeInTheDocument();
    expect(screen.queryByLabelText('From date')).not.toBeInTheDocument();
  });

  it('shows loading and error states', async () => {
    signIn('OWNER');
    server.use(...common(), http.get(`${API}/api/v1/purchases`, () => problem(403, 'ACCESS_DENIED', 'You do not have permission to perform this action.')));
    renderAt('/app/purchases');
    expect(screen.getByRole('status')).toBeInTheDocument();
    expect(await screen.findByRole('alert')).toHaveTextContent('You do not have permission');
  });

  it('shows a customer’s history on the customer page', async () => {
    signIn('OWNER');
    const urls: URL[] = [];
    server.use(...common(), http.get(`${API}/api/v1/purchases`, ({ request }) => {
      urls.push(new URL(request.url));
      return HttpResponse.json(page([purchase()]));
    }));
    renderAt(`/app/customers/${CUSTOMER}`);
    expect(await screen.findByRole('heading', { name: 'Rahul Sharma' })).toBeInTheDocument();
    expect(screen.getByText('+919876543210')).toBeInTheDocument();
    expect((await screen.findAllByText('Cappuccino and brownie')).length).toBeGreaterThan(0);
    expect(urls[0]?.searchParams.get('customerId')).toBe(CUSTOMER);
  });
});

describe('cancellation', () => {
  it('lets an owner cancel after confirming, with a reason', async () => {
    signIn('OWNER');
    const bodies: unknown[] = [];
    server.use(...common(), http.get(`${API}/api/v1/purchases/${PURCHASE}`, () => HttpResponse.json(purchase())),
      http.post(`${API}/api/v1/purchases/${PURCHASE}/cancel`, async ({ request }) => {
        bodies.push({ key: request.headers.get('Idempotency-Key'), body: await request.json() });
        return HttpResponse.json(purchase({ status: 'CANCELLED', cancelledAt: '2026-11-28T10:40:00Z', cancelledBy: ME, cancelReasonCode: 'DUPLICATE' }));
      }));
    const user = userEvent.setup();
    renderAt(`/app/purchases/${PURCHASE}`);
    const cancelButton = await screen.findByRole('button', { name: 'Cancel purchase' });
    expect(cancelButton).toBeDisabled();
    await user.selectOptions(screen.getByLabelText('Reason'), 'DUPLICATE');
    await user.click(cancelButton);
    expect(screen.getByRole('alertdialog')).toHaveTextContent('Cancel this ₹250.00 purchase?');
    await user.click(screen.getByRole('button', { name: 'Yes, cancel purchase' }));
    expect(await screen.findByRole('region', { name: 'Cancellation' })).toHaveTextContent('Duplicate entry');
    expect(within(screen.getByRole('region', { name: 'Purchase' })).getByText('Cancelled')).toBeInTheDocument();
    expect(bodies).toEqual([{ key: expect.stringMatching(/^[0-9a-f-]{36}$/), body: { reasonCode: 'DUPLICATE' } }]);
    expect(screen.queryByRole('button', { name: 'Cancel purchase' })).not.toBeInTheDocument();
  });

  it('requires a note for Other', async () => {
    signIn('MANAGER');
    server.use(...common(), http.get(`${API}/api/v1/purchases/${PURCHASE}`, () => HttpResponse.json(purchase())));
    const user = userEvent.setup();
    renderAt(`/app/purchases/${PURCHASE}`);
    await user.selectOptions(await screen.findByLabelText('Reason'), 'OTHER');
    expect(screen.getByRole('button', { name: 'Cancel purchase' })).toBeDisabled();
    await user.type(screen.getByLabelText('Note'), 'Charged at the other counter');
    expect(screen.getByRole('button', { name: 'Cancel purchase' })).toBeEnabled();
  });

  it('never shows the cancel action to staff', async () => {
    signIn('STAFF');
    server.use(...common(limitedCustomer as never), http.get(`${API}/api/v1/purchases/${PURCHASE}`, () => HttpResponse.json(purchase({ recordedBy: ME }))));
    renderAt(`/app/purchases/${PURCHASE}`);
    expect(await screen.findByText('₹250.00')).toBeInTheDocument();
    expect(screen.getByText('You')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Cancel purchase' })).not.toBeInTheDocument();
    expect(screen.queryByLabelText('Reason')).not.toBeInTheDocument();
  });

  it('shows cancellation details of an already cancelled purchase and handles not-found', async () => {
    signIn('OWNER');
    server.use(...common(), http.get(`${API}/api/v1/purchases/${PURCHASE}`, () => HttpResponse.json(purchase({
      status: 'CANCELLED', cancelledAt: '2026-11-28T10:40:00Z', cancelledBy: STAFF_USER, cancelReasonCode: 'OTHER', cancelNote: 'Wrong card',
    }))), http.get(`${API}/api/v1/purchases/00000000-0000-4000-8000-000000000000`, () => problem(404, 'PURCHASE_NOT_FOUND', 'No such purchase.')));
    renderAt(`/app/purchases/${PURCHASE}`);
    const section = await screen.findByRole('region', { name: 'Cancellation' });
    expect(section).toHaveTextContent('Other (explain)');
    expect(section).toHaveTextContent('Wrong card');
    expect(screen.queryByLabelText('Reason')).not.toBeInTheDocument();
  });
});

describe('navigation', () => {
  it('shows Purchases and Customers to staff but not Staff or Settings', async () => {
    signIn('STAFF');
    server.use(...common(limitedCustomer as never), http.get(`${API}/api/v1/businesses/me/qr`, () => HttpResponse.json({ joinUrl: 'http://x' })));
    renderAt('/app');
    const nav = await screen.findByRole('navigation', { name: 'Main' });
    expect(within(nav).getByText('Purchases')).toBeInTheDocument();
    expect(within(nav).getByText('Customers')).toBeInTheDocument();
    expect(within(nav).queryByText('Staff')).not.toBeInTheDocument();
    expect(within(nav).queryByText('Settings')).not.toBeInTheDocument();
  });

  it('staff search customers but do not get the browse list', async () => {
    signIn('STAFF');
    server.use(...common(limitedCustomer as never));
    renderAt('/app/customers');
    expect(await screen.findByLabelText('Search customers')).toBeInTheDocument();
    expect(screen.queryByRole('region', { name: 'All customers' })).not.toBeInTheDocument();
  });
});
