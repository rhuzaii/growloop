import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, it } from 'vitest';
import { applyTokenResponse, clearSession } from '../../lib/auth/session';
import { server } from '../../mocks/server';
import { API, renderAt, token } from '../../test/render';

const PROGRAM = '5e6f7a8b-9c0d-4e1f-8a2b-3c4d5e6f7a8b';
const CUSTOMER = '0b9a7f43-2c1d-4e8a-b6f5-7d3e2a1c9b08';

function signIn(role: 'OWNER' | 'MANAGER' | 'STAFF') {
  applyTokenResponse(token({ role, memberships: [{ businessId: 'b1', businessLabel: 'Coffee House', role }] }) as never);
}
afterEach(() => clearSession());

const stampRule = { kind: 'ONE_STAMP_PER_ELIGIBLE_PURCHASE', minimumPurchaseAmount: '100.00', currency: 'INR' };
function version(n: number, extra: Record<string, unknown> = {}) {
  return { programVersionId: `v${n}`, versionNumber: n, name: 'Coffee Club', description: null, earningRule: stampRule, rewardThreshold: 5,
    termsAndConditions: null, startsAt: null, endsAt: null, effectiveFrom: n ? '2026-11-28T09:00:00Z' : null, effectiveTo: null, createdBy: 'u1',
    createdAt: '2026-11-28T09:00:00Z', ...extra };
}
function program(status: 'DRAFT' | 'ACTIVE' | 'INACTIVE', extra: Record<string, unknown> = {}) {
  const current = version(1, status === 'DRAFT' ? { effectiveFrom: null } : {});
  return { programId: PROGRAM, businessId: 'b1', type: 'STAMPS', status, everActivated: status !== 'DRAFT', etag: '"3"', currentVersion: current,
    versionCount: 1, createdAt: '2026-11-28T09:00:00Z', updatedAt: '2026-11-28T09:00:00Z', versions: [current], statusHistory: [], ...extra };
}
const emptyPage = { items: [], page: 0, size: 10, totalElements: 0, totalPages: 0 };
const summary = { program: null, accounts: 3, outstandingBalance: 7, last30Days: { awards: 8, awarded: 8, reversals: 1, reversed: 1, adjustments: 0, adjusted: 0 } };
const problem = (status: number, code: string, detail: string) =>
  HttpResponse.json({ type: 'about:blank', title: code, status, code, detail, correlationId: 'c' }, { status, headers: { 'Content-Type': 'application/problem+json' } });

function layout() {
  return [http.get(`${API}/api/v1/businesses/me`, () => HttpResponse.json({ businessId: 'b1', name: 'Coffee House' }, { headers: { ETag: '"1"' } }))];
}

describe('loyalty dashboard', () => {
  it('invites the owner to create a program when there is none', async () => {
    signIn('OWNER');
    server.use(...layout(), http.get(`${API}/api/v1/loyalty/programs`, () => HttpResponse.json([])),
      http.get(`${API}/api/v1/loyalty/summary`, () => HttpResponse.json(summary)),
      http.get(`${API}/api/v1/loyalty/ledger`, () => HttpResponse.json(emptyPage)));
    renderAt('/app/loyalty');
    expect(await screen.findByRole('link', { name: 'Create loyalty program' })).toHaveAttribute('href', '/app/loyalty/programs/new');
  });

  it('shows metrics, the program and activity, and activates after confirmation', async () => {
    signIn('MANAGER');
    let status: 'DRAFT' | 'ACTIVE' = 'DRAFT';
    let activations = 0;
    server.use(...layout(),
      http.get(`${API}/api/v1/loyalty/programs`, () => HttpResponse.json([program(status)])),
      http.get(`${API}/api/v1/loyalty/programs/${PROGRAM}`, () => HttpResponse.json(program(status))),
      http.get(`${API}/api/v1/loyalty/summary`, () => HttpResponse.json(summary)),
      http.get(`${API}/api/v1/customers`, () => HttpResponse.json({ ...emptyPage, items: [] })),
      http.get(`${API}/api/v1/loyalty/ledger`, () => HttpResponse.json({ ...emptyPage, totalElements: 1, totalPages: 1, items: [
        { entryId: 'e1', accountId: 'a1', customerId: CUSTOMER, programId: PROGRAM, programVersionId: 'v1', loyaltyType: 'STAMPS', entryType: 'REVERSAL',
          delta: -1, balanceAfter: 2, accountSequence: 3, sourceType: 'PURCHASE', sourceId: 'p1', reason: 'DUPLICATE', actorId: null, createdAt: '2026-11-28T10:00:00Z' },
      ] })),
      http.post(`${API}/api/v1/loyalty/programs/${PROGRAM}/activate`, () => { activations++; status = 'ACTIVE'; return HttpResponse.json(program('ACTIVE')); }));
    const user = userEvent.setup();
    renderAt('/app/loyalty');
    const metrics = await screen.findByRole('region', { name: 'Loyalty metrics' });
    expect(metrics).toHaveTextContent('7 stamps');
    expect(await screen.findByText('1 stamp per purchase of ₹100.00 or more')).toBeInTheDocument();
    expect(await screen.findByText('Stamp reversed')).toBeInTheDocument();
    expect(screen.getByText('-1')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Activate' }));
    expect(activations).toBe(0);
    expect(screen.getByRole('alertdialog')).toHaveTextContent('Earlier purchases are not awarded');
    await user.click(screen.getByRole('button', { name: 'Yes, activate' }));
    expect(await screen.findByText(/Program activated/)).toBeInTheDocument();
    expect(activations).toBe(1);
  });

  it('shows the error state', async () => {
    signIn('OWNER');
    server.use(...layout(), http.get(`${API}/api/v1/loyalty/programs`, () => problem(403, 'ACCESS_DENIED', 'You do not have permission to perform this action.')));
    renderAt('/app/loyalty');
    expect(await screen.findByRole('alert')).toHaveTextContent('You do not have permission');
  });
});

describe('program form', () => {
  it('creates a points program with normalized amounts and previews it with the server', async () => {
    signIn('OWNER');
    let created: Record<string, unknown> | undefined;
    let previewBody: Record<string, unknown> | undefined;
    server.use(...layout(),
      http.post(`${API}/api/v1/loyalty/programs/preview`, async ({ request }) => {
        previewBody = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ loyaltyType: 'POINTS', results: [
          { amount: '99.00', outcome: 'NOTHING_TO_AWARD', award: 0 }, { amount: '100.00', outcome: 'AWARDED', award: 10 },
          { amount: '250.00', outcome: 'AWARDED', award: 20 }, { amount: '520.00', outcome: 'AWARDED', award: 50 }] });
      }),
      http.post(`${API}/api/v1/loyalty/programs`, async ({ request }) => {
        created = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(program('DRAFT'), { status: 201 });
      }),
      http.get(`${API}/api/v1/loyalty/programs`, () => HttpResponse.json([program('DRAFT')])),
      http.get(`${API}/api/v1/loyalty/programs/${PROGRAM}`, () => HttpResponse.json(program('DRAFT'))),
      http.get(`${API}/api/v1/loyalty/summary`, () => HttpResponse.json(summary)),
      http.get(`${API}/api/v1/loyalty/ledger`, () => HttpResponse.json(emptyPage)));
    const user = userEvent.setup();
    const router = renderAt('/app/loyalty/programs/new');
    await user.type(await screen.findByLabelText('Program name'), 'Bean Points');
    await user.click(screen.getByLabelText('Points'));
    expect(screen.getByLabelText('Points per step')).toHaveValue('10');
    await user.clear(screen.getByLabelText('Points for a reward'));
    await user.type(screen.getByLabelText('Points for a reward'), '100');
    expect(screen.getByRole('region', { name: 'Preview' })).toHaveTextContent('10 points for every ₹100.00 spent');
    await user.click(screen.getByRole('button', { name: 'Preview sample purchases' }));
    expect(await screen.findByText('₹250.00 → 20 points')).toBeInTheDocument();
    expect(screen.getByText('₹99.00 → nothing')).toBeInTheDocument();
    expect(previewBody).toMatchObject({ type: 'POINTS', amounts: ['99.00', '100.00', '250.00', '520.00'] });
    await user.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(router.state.location.pathname).toBe('/app/loyalty'));
    expect(created).toEqual({
      name: 'Bean Points', description: null, type: 'POINTS', rewardThreshold: 100, termsAndConditions: null, startsAt: null, endsAt: null,
      earningRule: { kind: 'POINTS_PER_AMOUNT_SPENT', amountStep: '100.00', pointsPerStep: 10, minimumPurchaseAmount: '0.00', currency: 'INR' },
    });
  });

  it('validates the form before saving', async () => {
    signIn('OWNER');
    let posts = 0;
    server.use(...layout(), http.post(`${API}/api/v1/loyalty/programs`, () => { posts++; return HttpResponse.json(program('DRAFT'), { status: 201 }); }));
    const user = userEvent.setup();
    renderAt('/app/loyalty/programs/new');
    await user.clear(await screen.findByLabelText('Minimum purchase (₹)'));
    await user.type(screen.getByLabelText('Minimum purchase (₹)'), '10.555');
    await user.clear(screen.getByLabelText('Stamps for a reward'));
    await user.type(screen.getByLabelText('Stamps for a reward'), '0');
    await user.click(screen.getByRole('button', { name: 'Save' }));
    expect(screen.getByText('Enter a program name.')).toBeInTheDocument();
    expect(screen.getByText('Enter an amount, for example 100 or 99.50.')).toBeInTheDocument();
    expect(screen.getByText('Enter a whole number from 1 to 100,000.')).toBeInTheDocument();
    expect(posts).toBe(0);
  });

  it('saves changes to an activated program as a new version with If-Match and a locked type', async () => {
    signIn('OWNER');
    let ifMatch: string | null = null;
    server.use(...layout(),
      http.get(`${API}/api/v1/loyalty/programs/${PROGRAM}`, () => HttpResponse.json(program('ACTIVE'))),
      http.put(`${API}/api/v1/loyalty/programs/${PROGRAM}`, ({ request }) => {
        ifMatch = request.headers.get('If-Match');
        return HttpResponse.json(program('ACTIVE', { versionCount: 2 }));
      }),
      http.get(`${API}/api/v1/loyalty/programs`, () => HttpResponse.json([program('ACTIVE')])),
      http.get(`${API}/api/v1/loyalty/summary`, () => HttpResponse.json(summary)),
      http.get(`${API}/api/v1/loyalty/ledger`, () => HttpResponse.json(emptyPage)));
    const user = userEvent.setup();
    renderAt(`/app/loyalty/programs/${PROGRAM}/edit`);
    expect(await screen.findByText(/Saving creates version 2/)).toBeInTheDocument();
    expect(screen.getByLabelText('Points')).toBeDisabled();
    await user.click(screen.getByRole('button', { name: 'Save as new version' }));
    await waitFor(() => expect(ifMatch).toBe('"3"'));
  });
});

const ACCOUNT = { accountId: 'a1', customerId: CUSTOMER, programId: PROGRAM, loyaltyType: 'STAMPS', balance: 3, heldBalance: 0, availableBalance: 3,
  lastActivityAt: '2026-11-28T10:00:00Z', rewardThreshold: 5, recentEntries: [] };
const CUSTOMER_FULL = { view: 'FULL', customerId: CUSTOMER, fullName: 'Rahul Sharma', mobileNumber: '+919876543210', email: null, dateOfBirth: null,
  registeredAt: '2026-11-28T10:02:00Z', membershipStatus: 'ACTIVE', marketingConsent: false, totalPurchases: 3, lastPurchaseAt: null, loyaltyType: 'STAMPS', loyaltyBalance: 3 };

describe('role-based UI', () => {
  it('shows staff the balance but no adjustment form', async () => {
    signIn('STAFF');
    server.use(...layout(), http.get(`${API}/api/v1/customers/${CUSTOMER}`, () => HttpResponse.json(CUSTOMER_FULL)),
      http.get(`${API}/api/v1/purchases`, () => HttpResponse.json(emptyPage)),
      http.get(`${API}/api/v1/loyalty/accounts/${CUSTOMER}`, () => HttpResponse.json(ACCOUNT)));
    renderAt(`/app/customers/${CUSTOMER}`);
    expect(await screen.findByTestId('loyalty-balance')).toHaveTextContent('3 stamps');
    expect(screen.queryByRole('form', { name: 'Adjust balance' })).not.toBeInTheDocument();
  });

  it('hides Loyalty management from staff', async () => {
    signIn('STAFF');
    server.use(...layout(), http.get(`${API}/api/v1/businesses/me/qr`, () => HttpResponse.json({ joinUrl: 'http://x' })));
    renderAt('/app');
    const nav = await screen.findByRole('navigation', { name: 'Main' });
    expect(within(nav).queryByText('Loyalty')).not.toBeInTheDocument();
  });

  it('shows a customer’s loyalty and lets a manager post an adjustment, but not staff', async () => {
    const account = { accountId: 'a1', customerId: CUSTOMER, programId: PROGRAM, loyaltyType: 'STAMPS', balance: 3, heldBalance: 0, availableBalance: 3,
      lastActivityAt: '2026-11-28T10:00:00Z', rewardThreshold: 5, recentEntries: [
        { entryId: 'e1', accountId: 'a1', customerId: CUSTOMER, programId: PROGRAM, programVersionId: 'v1', loyaltyType: 'STAMPS', entryType: 'EARN', delta: 1,
          balanceAfter: 3, accountSequence: 3, sourceType: 'PURCHASE', sourceId: 'p1', reason: null, actorId: null, createdAt: '2026-11-28T10:00:00Z' }] };
    const customer = { view: 'FULL', customerId: CUSTOMER, fullName: 'Rahul Sharma', mobileNumber: '+919876543210', email: null, dateOfBirth: null,
      registeredAt: '2026-11-28T10:02:00Z', membershipStatus: 'ACTIVE', marketingConsent: false, totalPurchases: 3, lastPurchaseAt: null, loyaltyType: 'STAMPS', loyaltyBalance: 3 };
    const adjustments: { key: string | null; body: unknown }[] = [];
    const handlers = [...layout(),
      http.get(`${API}/api/v1/customers/${CUSTOMER}`, () => HttpResponse.json(customer)),
      http.get(`${API}/api/v1/purchases`, () => HttpResponse.json(emptyPage)),
      http.get(`${API}/api/v1/loyalty/accounts/${CUSTOMER}`, () => HttpResponse.json(account)),
      http.post(`${API}/api/v1/loyalty/adjustments`, async ({ request }) => {
        adjustments.push({ key: request.headers.get('Idempotency-Key'), body: await request.json() });
        return HttpResponse.json({ ...account.recentEntries[0], entryType: 'ADJUSTMENT', delta: 1, balanceAfter: 4 }, { status: 201 });
      })];
    signIn('MANAGER');
    server.use(...handlers);
    const user = userEvent.setup();
    renderAt(`/app/customers/${CUSTOMER}`);
    expect(await screen.findByTestId('loyalty-balance')).toHaveTextContent('3 stamps');
    expect(screen.getByRole('progressbar', { name: 'Progress to reward' })).toHaveAttribute('aria-valuenow', '60');
    expect(screen.getByText('Stamp earned')).toBeInTheDocument();
    await user.type(screen.getByLabelText('Change'), '1');
    await user.type(screen.getByLabelText('Reason'), 'Missed');
    await user.click(screen.getByRole('button', { name: 'Post adjustment' }));
    expect(await screen.findByText('Adjustment posted. New balance: 4.')).toBeInTheDocument();
    expect(adjustments[0]).toEqual({ key: expect.stringMatching(/^[0-9a-f-]{36}$/), body: { customerId: CUSTOMER, delta: 1, reason: 'Missed' } });

  });
});
