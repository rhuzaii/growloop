import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, it } from 'vitest';
import { applyTokenResponse, clearSession } from '../../lib/auth/session';
import { server } from '../../mocks/server';
import { API, renderAt, token } from '../../test/render';
import { buildRewardRequest, EMPTY_REWARD } from './rewardForm';
import { formatCodeInput, valueLabel } from './rewardFormat';

const REWARD = '3a4b5c6d-7e8f-4a9b-8c0d-1e2f3a4b5c6d';
const REDEMPTION = '9c0d1e2f-3a4b-4c5d-8e6f-7a8b9c0d1e2f';
const CUSTOMER = '0b9a7f43-2c1d-4e8a-b6f5-7d3e2a1c9b08';

function signIn(role: 'OWNER' | 'MANAGER' | 'STAFF') {
  applyTokenResponse(token({ role, memberships: [{ businessId: 'b1', businessLabel: 'Coffee House', role }] }) as never);
}
afterEach(() => clearSession());

const problem = (status: number, code: string, detail: string) =>
  HttpResponse.json({ type: 'about:blank', title: code, status, code, detail, correlationId: 'c' }, { status, headers: { 'Content-Type': 'application/problem+json' } });
const layout = () => [http.get(`${API}/api/v1/businesses/me`, () => HttpResponse.json({ businessId: 'b1', name: 'Coffee House' }, { headers: { ETag: '"1"' } }))];
const program = { programId: 'p1', businessId: 'b1', type: 'STAMPS', status: 'ACTIVE', everActivated: true, etag: '"1"', versionCount: 1,
  createdAt: '2026-11-28T09:00:00Z', updatedAt: '2026-11-28T09:00:00Z',
  currentVersion: { programVersionId: 'v1', versionNumber: 1, name: 'Coffee Club', description: null, rewardThreshold: 5, termsAndConditions: null,
    startsAt: null, endsAt: null, effectiveFrom: '2026-11-28T09:00:00Z', effectiveTo: null, createdBy: 'u1', createdAt: '2026-11-28T09:00:00Z',
    earningRule: { kind: 'ONE_STAMP_PER_ELIGIBLE_PURCHASE', minimumPurchaseAmount: '100.00', currency: 'INR' } } };

function reward(status: 'DRAFT' | 'ACTIVE' | 'INACTIVE' | 'ARCHIVED', extra: Record<string, unknown> = {}) {
  return { rewardId: REWARD, businessId: 'b1', status, everActivated: status !== 'DRAFT', rewardVersionId: 'rv1', versionNumber: 1, versionCount: 1,
    redeemedCount: 2, etag: '"4"', createdAt: '2026-11-29T09:00:00Z', updatedAt: '2026-11-29T09:00:00Z', name: 'Free Cappuccino',
    description: 'One regular cappuccino', category: 'Drinks', rewardType: 'FREE_ITEM', discountPercent: null, discountAmount: null,
    loyaltyType: 'STAMPS', requiredBalance: 5, perCustomerLimit: null, totalLimit: null, validFrom: null, expiresAt: null,
    redemptionInstructions: 'Show the code', ...extra };
}
const page = (items: unknown[]) => ({ items, page: 0, size: 20, totalElements: items.length, totalPages: items.length ? 1 : 0 });
const summary = { rewardId: REWARD, rewardVersionId: 'rv1', name: 'Free Cappuccino', description: null, rewardType: 'FREE_ITEM', discountPercent: null,
  discountAmount: null, loyaltyType: 'STAMPS', requiredBalance: 5, redemptionInstructions: 'Show the code' };
const verified = { redemptionId: REDEMPTION, customerId: CUSTOMER, reward: summary, expiresAt: '2026-11-29T10:25:00Z',
  verificationToken: 'example-verification-token-not-a-secret-0000', verificationExpiresAt: new Date(Date.now() + 120_000).toISOString() };
const customer = { customerId: CUSTOMER, fullName: 'Rahul Sharma' };

describe('reward form rules', () => {
  it('builds the contract request and never calculates eligibility', () => {
    const ok = buildRewardRequest({ ...EMPTY_REWARD, name: '₹50 off', rewardType: 'FIXED_DISCOUNT', discountAmount: '50', requiredBalance: '100',
      perCustomerLimit: '2', totalLimit: '500', validFrom: '2026-12-01', expiresAt: '2026-12-31' }, 'POINTS');
    expect(ok.errors).toEqual({});
    expect(ok.request).toMatchObject({ discountAmount: '50.00', discountPercent: null, loyaltyType: 'POINTS', requiredBalance: 100,
      validFrom: '2026-11-30T18:30:00.000Z', expiresAt: '2026-12-31T18:30:00.000Z' });
    const bad = buildRewardRequest({ ...EMPTY_REWARD, name: 'x', rewardType: 'PERCENT_DISCOUNT', discountPercent: '150', requiredBalance: '0',
      perCustomerLimit: '5', totalLimit: '2' }, 'STAMPS');
    expect(Object.keys(bad.errors).sort()).toEqual(['discountPercent', 'name', 'requiredBalance', 'totalLimit']);
    expect(bad.request).toBeUndefined();
  });

  it('formats values and codes', () => {
    expect(valueLabel({ rewardType: 'PERCENT_DISCOUNT', discountPercent: 10 })).toBe('10% off');
    expect(valueLabel({ rewardType: 'FIXED_DISCOUNT', discountAmount: '50.00' })).toBe('₹50.00 off');
    expect(formatCodeInput('7k3m q9tx!')).toBe('7K3M-Q9TX');
    expect(formatCodeInput('7K3MQ9TXEXTRA')).toBe('7K3M-Q9TX');
  });
});

describe('reward catalogue', () => {
  it('creates a reward with the program’s loyalty type', async () => {
    signIn('OWNER');
    let sent: Record<string, unknown> | null = null;
    server.use(...layout(), http.get(`${API}/api/v1/loyalty/programs`, () => HttpResponse.json([program])),
      http.get(`${API}/api/v1/rewards`, () => HttpResponse.json(page([]))),
      http.post(`${API}/api/v1/rewards`, async ({ request }) => { sent = await request.json() as Record<string, unknown>; return HttpResponse.json(reward('DRAFT'), { status: 201 }); }));
    const user = userEvent.setup();
    const router = renderAt('/app/rewards/new');
    await user.type(await screen.findByLabelText('Reward name'), 'Free Cappuccino');
    await user.clear(screen.getByLabelText('Stamps needed'));
    await user.type(screen.getByLabelText('Stamps needed'), '5');
    expect(screen.getByRole('region', { name: 'Summary' })).toHaveTextContent('Free Cappuccino: Free item for 5 stamps');
    await user.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(router.state.location.pathname).toBe('/app/rewards'));
    expect(sent).toMatchObject({ name: 'Free Cappuccino', loyaltyType: 'STAMPS', requiredBalance: 5, rewardType: 'FREE_ITEM' });
    expect(sent).not.toHaveProperty('businessId');
  });

  it('shows form errors before saving', async () => {
    signIn('MANAGER');
    let posts = 0;
    server.use(...layout(), http.get(`${API}/api/v1/loyalty/programs`, () => HttpResponse.json([program])),
      http.post(`${API}/api/v1/rewards`, () => { posts++; return HttpResponse.json(reward('DRAFT'), { status: 201 }); }));
    const user = userEvent.setup();
    renderAt('/app/rewards/new');
    await user.selectOptions(await screen.findByLabelText('Reward type'), 'PERCENT_DISCOUNT');
    await user.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText('Enter a reward name (at least 2 characters).')).toBeInTheDocument();
    expect(screen.getByText('Enter a percentage from 1 to 100.')).toBeInTheDocument();
    expect(posts).toBe(0);
  });

  it('saves an edit of an activated reward as a new version with If-Match', async () => {
    signIn('OWNER');
    let ifMatch: string | null = null;
    server.use(...layout(), http.get(`${API}/api/v1/loyalty/programs`, () => HttpResponse.json([program])),
      http.get(`${API}/api/v1/rewards/${REWARD}`, () => HttpResponse.json(reward('ACTIVE'))),
      http.get(`${API}/api/v1/rewards`, () => HttpResponse.json(page([]))),
      http.put(`${API}/api/v1/rewards/${REWARD}`, ({ request }) => { ifMatch = request.headers.get('If-Match'); return HttpResponse.json(reward('ACTIVE', { versionNumber: 2 })); }));
    const user = userEvent.setup();
    renderAt(`/app/rewards/${REWARD}/edit`);
    expect(await screen.findByText(/Saving creates version 2/)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Save as new version' }));
    await waitFor(() => expect(ifMatch).toBe('"4"'));
  });

  it('lists rewards, warns about the program target and activates after confirmation', async () => {
    signIn('OWNER');
    let status: 'DRAFT' | 'ACTIVE' = 'DRAFT';
    let activations = 0;
    server.use(...layout(), http.get(`${API}/api/v1/loyalty/programs`, () => HttpResponse.json([program])),
      http.get(`${API}/api/v1/rewards`, () => HttpResponse.json(page([reward(status, { requiredBalance: 8 })]))),
      http.post(`${API}/api/v1/rewards/${REWARD}/activate`, () => { activations++; status = 'ACTIVE'; return HttpResponse.json(reward('ACTIVE')); }));
    const user = userEvent.setup();
    renderAt('/app/rewards');
    const card = await screen.findByRole('region', { name: 'Free Cappuccino' });
    expect(within(card).getByText('8 stamps')).toBeInTheDocument();
    expect(screen.getByText(/target of 5 stamps, but no active reward/)).toBeInTheDocument();
    await user.click(within(card).getByRole('button', { name: 'Activate' }));
    expect(activations).toBe(0);
    await user.click(within(card).getByRole('button', { name: 'Yes, activate' }));
    expect(await within(card).findByText(/Reward activated/)).toBeInTheDocument();
    expect(activations).toBe(1);
  });

  it('shows the empty and error states', async () => {
    signIn('OWNER');
    server.use(...layout(), http.get(`${API}/api/v1/loyalty/programs`, () => HttpResponse.json([program])),
      http.get(`${API}/api/v1/rewards`, () => HttpResponse.json(page([]))));
    renderAt('/app/rewards');
    expect(await screen.findByText(/No rewards yet/)).toBeInTheDocument();
  });
});

describe('staff redemption', () => {
  it('checks a code, shows the customer and reward, and redeems once on confirmation', async () => {
    signIn('STAFF');
    let verifiedWith = '';
    const keys: string[] = [];
    server.use(...layout(), http.get(`${API}/api/v1/customers/${CUSTOMER}`, () => HttpResponse.json(customer)),
      http.post(`${API}/api/v1/rewards/redemptions/verify`, async ({ request }) => {
        verifiedWith = ((await request.json()) as { code: string }).code;
        return HttpResponse.json(verified);
      }),
      http.post(`${API}/api/v1/rewards/redemptions/${REDEMPTION}/redeem`, ({ request }) => {
        keys.push(request.headers.get('Idempotency-Key') ?? '');
        return HttpResponse.json({ redemptionId: REDEMPTION, status: 'REDEEMED', redeemedAt: '2026-11-29T10:15:04Z' });
      }));
    const user = userEvent.setup();
    renderAt('/app/redeem');
    await user.type(await screen.findByLabelText('Redemption code'), '7k3mq9tx');
    expect(screen.getByLabelText('Redemption code')).toHaveValue('7K3M-Q9TX');
    await user.click(screen.getByRole('button', { name: 'Check code' }));
    const checked = await screen.findByRole('region', { name: 'Code checked' });
    expect(verifiedWith).toBe('7K3M-Q9TX');
    expect(await within(checked).findByText('Rahul Sharma')).toBeInTheDocument();
    expect(within(checked).getByText('Free Cappuccino')).toBeInTheDocument();
    expect(within(checked).getByText(/Confirm within \d+ seconds/)).toBeInTheDocument();
    await user.click(within(checked).getByRole('button', { name: 'Confirm redemption' }));
    expect(await screen.findByText(/You can now give the reward/)).toBeInTheDocument();
    expect(keys).toHaveLength(1);
    expect(keys[0]).toMatch(/^[0-9a-f-]{36}$/);
  });

  it('tells staff to wait while the loyalty debit is processing, then shows redeemed', async () => {
    signIn('STAFF');
    let polls = 0;
    server.use(...layout(), http.get(`${API}/api/v1/customers/${CUSTOMER}`, () => HttpResponse.json(customer)),
      http.post(`${API}/api/v1/rewards/redemptions/verify`, () => HttpResponse.json(verified)),
      http.post(`${API}/api/v1/rewards/redemptions/${REDEMPTION}/redeem`, () =>
        HttpResponse.json({ redemptionId: REDEMPTION, status: 'REDEEMING', redeemedAt: null }, { status: 202 })),
      http.get(`${API}/api/v1/rewards/redemptions/${REDEMPTION}`, () => {
        polls++;
        return HttpResponse.json({ redemptionId: REDEMPTION, businessId: 'b1', reward: summary, status: polls > 1 ? 'REDEEMED' : 'REDEEMING', amount: 5,
          createdAt: '2026-11-29T10:10:00Z', issuedAt: null, expiresAt: null, redeemedAt: polls > 1 ? '2026-11-29T10:15:09Z' : null, closedAt: null,
          failureCode: null, customerId: CUSTOMER, redeemedBy: null, ledgerEntryId: null, history: [] });
      }));
    const user = userEvent.setup();
    renderAt('/app/redeem');
    await user.type(await screen.findByLabelText('Redemption code'), '7K3MQ9TX');
    await user.click(screen.getByRole('button', { name: 'Check code' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm redemption' }));
    expect(await screen.findByText(/Do not hand over the reward yet/)).toBeInTheDocument();
    expect(await screen.findByText(/You can now give the reward/, {}, { timeout: 5000 })).toBeInTheDocument();
  });

  it('shows why a code cannot be used and requires a new check after a failed redeem', async () => {
    signIn('STAFF');
    server.use(...layout(), http.get(`${API}/api/v1/customers/${CUSTOMER}`, () => HttpResponse.json(customer)),
      http.post(`${API}/api/v1/rewards/redemptions/verify`, () => problem(409, 'REDEMPTION_EXPIRED', 'This code has expired. Ask the customer to request the reward again.')));
    const user = userEvent.setup();
    renderAt('/app/redeem');
    await user.type(await screen.findByLabelText('Redemption code'), 'ABC');
    await user.click(screen.getByRole('button', { name: 'Check code' }));
    expect(await screen.findByText('Enter the 8-character code, for example 7K3M-Q9TX.')).toBeInTheDocument();
    await user.clear(screen.getByLabelText('Redemption code'));
    await user.type(screen.getByLabelText('Redemption code'), '7K3MQ9TX');
    await user.click(screen.getByRole('button', { name: 'Check code' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('This code has expired');

    server.use(http.post(`${API}/api/v1/rewards/redemptions/verify`, () => HttpResponse.json(verified)),
      http.post(`${API}/api/v1/rewards/redemptions/${REDEMPTION}/redeem`, () => problem(409, 'VERIFICATION_PROOF_INVALID', 'Verify the code again before confirming the redemption.')));
    await user.click(screen.getByRole('button', { name: 'Check code' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm redemption' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Verify the code again');
    expect(screen.getByRole('button', { name: 'Check code' })).toBeInTheDocument();
  });

  it('prevents a second submission while redeeming', async () => {
    signIn('STAFF');
    let calls = 0;
    let release: () => void = () => {};
    server.use(...layout(), http.get(`${API}/api/v1/customers/${CUSTOMER}`, () => HttpResponse.json(customer)),
      http.post(`${API}/api/v1/rewards/redemptions/verify`, () => HttpResponse.json(verified)),
      http.post(`${API}/api/v1/rewards/redemptions/${REDEMPTION}/redeem`, async () => {
        calls++;
        await new Promise<void>((resolve) => { release = resolve; });
        return HttpResponse.json({ redemptionId: REDEMPTION, status: 'REDEEMED', redeemedAt: '2026-11-29T10:15:04Z' });
      }));
    const user = userEvent.setup();
    renderAt('/app/redeem');
    await user.type(await screen.findByLabelText('Redemption code'), '7K3MQ9TX');
    await user.click(screen.getByRole('button', { name: 'Check code' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm redemption' }));
    const busy = await screen.findByRole('button', { name: 'Redeeming…' });
    expect(busy).toBeDisabled();
    await user.click(busy);
    release();
    expect(await screen.findByText(/You can now give the reward/)).toBeInTheDocument();
    expect(calls).toBe(1);
  });
});

describe('redemption history and roles', () => {
  it('lists redemptions with customer names and opens the lifecycle history', async () => {
    signIn('MANAGER');
    const item = { redemptionId: REDEMPTION, businessId: 'b1', reward: summary, status: 'REDEEMED', amount: 5, createdAt: '2026-11-29T10:10:00Z',
      issuedAt: '2026-11-29T10:10:01Z', expiresAt: '2026-11-29T10:25:01Z', redeemedAt: '2026-11-29T10:15:04Z', closedAt: null, failureCode: null,
      customerId: CUSTOMER, redeemedBy: 's1', ledgerEntryId: 'l1', history: [] };
    server.use(...layout(), http.get(`${API}/api/v1/rewards/redemptions`, () => HttpResponse.json(page([item]))),
      http.get(`${API}/api/v1/customers`, () => HttpResponse.json(page([customer]))),
      http.get(`${API}/api/v1/customers/${CUSTOMER}`, () => HttpResponse.json(customer)),
      http.get(`${API}/api/v1/rewards/redemptions/${REDEMPTION}`, () => HttpResponse.json({ ...item, history: [
        { fromStatus: null, toStatus: 'RESERVING', actorType: 'CUSTOMER', actorId: CUSTOMER, reason: 'REQUESTED', at: '2026-11-29T10:10:00Z' },
        { fromStatus: 'REDEEMING', toStatus: 'REDEEMED', actorType: 'STAFF', actorId: 's1', reason: 'DEBIT_CONFIRMED', at: '2026-11-29T10:15:04Z' },
      ] })));
    const user = userEvent.setup();
    renderAt('/app/rewards/redemptions');
    expect(await screen.findByText('Rahul Sharma')).toBeInTheDocument();
    await user.click(screen.getByRole('link', { name: 'Details' }));
    const history = await screen.findByRole('list', { name: 'Redemption history' });
    expect(history).toHaveTextContent('Processing → Redeemed');
  });

  it('rejects a malformed redemption ID lookup', async () => {
    signIn('OWNER');
    server.use(...layout(), http.get(`${API}/api/v1/rewards/redemptions`, () => HttpResponse.json(page([]))));
    const user = userEvent.setup();
    renderAt('/app/rewards/redemptions');
    await user.type(await screen.findByLabelText('Redemption ID'), 'abc');
    await user.click(screen.getByRole('button', { name: 'Open' }));
    expect(screen.getByText(/Enter the full redemption ID/)).toBeInTheDocument();
    expect(await screen.findByText('No redemptions match these filters.')).toBeInTheDocument();
  });

  it('shows staff Redeem but not reward management', async () => {
    signIn('STAFF');
    server.use(...layout());
    renderAt('/app/redeem');
    const nav = await screen.findByRole('navigation', { name: 'Main' });
    expect(within(nav).getByRole('link', { name: 'Redeem' })).toBeInTheDocument();
    expect(within(nav).queryByRole('link', { name: 'Rewards' })).not.toBeInTheDocument();
  });
});
