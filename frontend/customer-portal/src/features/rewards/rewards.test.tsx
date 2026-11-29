import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { applyTokenResponse, clearSession } from '../../lib/auth/session';
import { rememberCafe } from '../../lib/cafes';
import { server } from '../../mocks/server';
import { API, renderAt, token } from '../../test/render';
import { pendingRetry } from '../home/retryPolicy';
import { countdown, valueLabel } from './rewardLabels';

const B1 = '1c2d3e4f-5a6b-4c7d-8e9f-0a1b2c3d4e5f';
const REWARD = '3a4b5c6d-7e8f-4a9b-8c0d-1e2f3a4b5c6d';
const REDEMPTION = '9c0d1e2f-3a4b-4c5d-8e6f-7a8b9c0d1e2f';
const profile = { customerId: 'c1', fullName: 'Meera Iyer', mobileNumber: '+919812345678', email: null, dateOfBirth: null, registeredAt: '2026-11-28T10:02:00Z',
  memberships: [{ businessId: B1, membershipStatus: 'ACTIVE', joinedAt: '2026-11-28T10:02:00Z' }] };
const summary = { rewardId: REWARD, rewardVersionId: 'rv1', name: 'Free Cappuccino', description: 'One regular cappuccino', rewardType: 'FREE_ITEM',
  discountPercent: null, discountAmount: null, loyaltyType: 'STAMPS', requiredBalance: 5, redemptionInstructions: 'Show the code before paying.' };
function reward(status: string, extra: Record<string, unknown> = {}) {
  return { rewardId: REWARD, businessId: B1, rewardVersionId: 'rv1', name: 'Free Cappuccino', description: 'One regular cappuccino', category: 'Drinks',
    rewardType: 'FREE_ITEM', discountPercent: null, discountAmount: null, loyaltyType: 'STAMPS', requiredBalance: 5, perCustomerLimit: null, validFrom: null,
    expiresAt: null, redemptionInstructions: 'Show the code before paying.',
    eligibility: { status, projectedBalance: status === 'NEEDS_MORE_BALANCE' ? 3 : 6, requiredBalance: 5, remaining: status === 'NEEDS_MORE_BALANCE' ? 2 : 0,
      openRedemptionId: status === 'REDEMPTION_OPEN' ? REDEMPTION : null, redeemedByCustomer: 0 }, ...extra };
}
function redemption(status: string, extra: Record<string, unknown> = {}) {
  return { redemptionId: REDEMPTION, businessId: B1, reward: summary, status, amount: 5, createdAt: '2026-11-29T10:10:00Z', issuedAt: '2026-11-29T10:10:01Z',
    expiresAt: new Date(Date.now() + 15 * 60_000).toISOString(), redeemedAt: null, closedAt: null, failureCode: null, ...extra };
}
const page = (items: unknown[]) => ({ items, page: 0, size: 50, totalElements: items.length, totalPages: items.length ? 1 : 0 });
const problem = (status: number, code: string, detail: string) => HttpResponse.json({ type: 'about:blank', title: code, status, code, detail,
  correlationId: 'c' }, { status, headers: { 'Content-Type': 'application/problem+json' } });
const notifications = (items: unknown[], unread: number) => ({ ...page(items), unreadCount: unread });

beforeEach(() => {
  applyTokenResponse(token() as never);
  rememberCafe({ businessId: B1, name: 'Coffee House', joinSlug: 'coffee-house' });
  pendingRetry.delayMs = 0;
  server.use(http.get(`${API}/api/v1/customers/me`, () => HttpResponse.json(profile)),
    http.get(`${API}/api/v1/rewards/me/notifications`, () => HttpResponse.json(notifications([], 0))));
});
afterEach(() => {
  clearSession();
  localStorage.clear();
});

describe('labels', () => {
  it('describes values and time left', () => {
    expect(valueLabel({ rewardType: 'PERCENT_DISCOUNT', discountPercent: 10 })).toBe('10% off');
    expect(valueLabel({ rewardType: 'FREE_ADD_ON' })).toBe('Free add-on');
    expect(countdown(905)).toBe('15:05');
    expect(countdown(9)).toBe('0:09');
  });
});

describe('customer rewards', () => {
  it('shows the catalogue with requirements and hints, the wallet and the history', async () => {
    server.use(
      http.get(`${API}/api/v1/rewards`, () => HttpResponse.json(page([reward('NEEDS_MORE_BALANCE'),
        reward('ELIGIBLE', { rewardId: 'r2', name: '₹50 off', rewardType: 'FIXED_DISCOUNT', discountAmount: '50.00' })]))),
      http.get(`${API}/api/v1/rewards/me/unlocks`, ({ request }) => {
        const status = new URL(request.url).searchParams.get('status');
        const all = [
          { unlockId: 'u1', businessId: B1, reward: summary, status: 'AVAILABLE', balanceAtUnlock: 5, unlockedAt: '2026-11-29T09:00:00Z', redemptionId: null,
            rewardExpiresAt: null, resolvedAt: null },
          { unlockId: 'u2', businessId: B1, reward: summary, status: 'REDEEMED', balanceAtUnlock: 5, unlockedAt: '2026-11-20T09:00:00Z', redemptionId: REDEMPTION,
            rewardExpiresAt: null, resolvedAt: '2026-11-21T09:00:00Z' },
        ];
        return HttpResponse.json(page(status ? all.filter((u) => u.status === status) : all));
      }),
      http.get(`${API}/api/v1/rewards/me/redemptions`, () => HttpResponse.json(page([redemption('REDEEMED', { redeemedAt: '2026-11-21T09:00:00Z' })]))));
    const user = userEvent.setup();
    renderAt('/home/rewards');
    const available = await screen.findByRole('list', { name: 'Available rewards' });
    expect(within(available).getByText('Free item · 5 stamps')).toBeInTheDocument();
    expect(within(available).getByText('2 stamps to go')).toBeInTheDocument();
    expect(within(available).getByText('You can redeem this now')).toBeInTheDocument();
    expect(within(available).getByText('₹50.00 off · 5 stamps')).toBeInTheDocument();
    const wallet = await screen.findByRole('list', { name: 'My rewards' });
    expect(within(wallet).getAllByRole('listitem')).toHaveLength(2);
    await user.click(screen.getByRole('button', { name: 'Redeemed' }));
    await waitFor(() => expect(within(screen.getByRole('list', { name: 'My rewards' })).getAllByRole('listitem')).toHaveLength(1));
    expect(await screen.findByRole('list', { name: 'Redemption history' })).toHaveTextContent('Redeemed');
  });

  it('cannot redeem without enough balance (the button is disabled; the server still decides)', async () => {
    server.use(http.get(`${API}/api/v1/rewards/${REWARD}`, () => HttpResponse.json(reward('NEEDS_MORE_BALANCE'))));
    renderAt(`/home/rewards/${REWARD}`);
    expect(await screen.findByText('2 stamps to go')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Redeem' })).toBeDisabled();
    expect(screen.getByRole('progressbar')).toHaveAttribute('aria-valuenow', '60');
  });

  it('redeems: shows the code, QR, countdown and instructions, then the server-confirmed status', async () => {
    let status = 'ISSUED';
    let key = '';
    server.use(http.get(`${API}/api/v1/rewards/${REWARD}`, () => HttpResponse.json(reward('ELIGIBLE'))),
      http.post(`${API}/api/v1/rewards/${REWARD}/redemptions`, ({ request }) => {
        key = request.headers.get('Idempotency-Key') ?? '';
        return HttpResponse.json({ redemptionId: REDEMPTION, status: 'ISSUED', code: '7K3M-Q9TX', expiresAt: redemption('ISSUED').expiresAt, reward: summary },
          { status: 201 });
      }),
      http.get(`${API}/api/v1/rewards/me/redemptions/${REDEMPTION}`, () => HttpResponse.json(redemption(status,
        status === 'REDEEMED' ? { redeemedAt: '2026-11-29T10:15:04Z' } : {}))));
    const user = userEvent.setup();
    renderAt(`/home/rewards/${REWARD}`);
    await user.click(await screen.findByRole('button', { name: 'Redeem' }));
    const code = await screen.findByRole('region', { name: 'Your code' });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(within(code).getByText('7K3M-Q9TX')).toBeInTheDocument();
    expect(within(code).getByRole('img', { name: 'QR code for 7K3M-Q9TX' })).toBeInTheDocument();
    expect(within(code).getByText(/Expires in 1[45]:\d\d/)).toBeInTheDocument();
    expect(within(code).getByText('Show the code before paying.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /mark.*redeemed/i })).not.toBeInTheDocument();
    status = 'REDEEMED';
    expect(await screen.findByText(/Enjoy! Redeemed/, {}, { timeout: 5000 })).toBeInTheDocument();
    expect(screen.queryByText('7K3M-Q9TX')).not.toBeInTheDocument();
  });

  it('waits while the reservation is pending, then asks for the code', async () => {
    let status = 'RESERVING';
    server.use(http.get(`${API}/api/v1/rewards/${REWARD}`, () => HttpResponse.json(reward('ELIGIBLE'))),
      http.post(`${API}/api/v1/rewards/${REWARD}/redemptions`, () => HttpResponse.json({ redemptionId: REDEMPTION, status: 'RESERVING' }, { status: 202 })),
      http.get(`${API}/api/v1/rewards/me/redemptions/${REDEMPTION}`, () => HttpResponse.json(redemption(status))),
      http.post(`${API}/api/v1/rewards/me/redemptions/${REDEMPTION}/code`, () =>
        HttpResponse.json({ redemptionId: REDEMPTION, status: 'ISSUED', code: 'ABCD-1234', expiresAt: redemption('ISSUED').expiresAt, reward: summary })));
    const user = userEvent.setup();
    renderAt(`/home/rewards/${REWARD}`);
    await user.click(await screen.findByRole('button', { name: 'Redeem' }));
    expect(await screen.findByText(/Reserving your stamps or points/)).toBeInTheDocument();
    status = 'ISSUED';
    await user.click(await screen.findByRole('button', { name: 'Show my code' }, { timeout: 5000 }));
    expect(await screen.findByText('ABCD-1234')).toBeInTheDocument();
  });

  it('shows why a request failed', async () => {
    server.use(http.get(`${API}/api/v1/rewards/${REWARD}`, () => HttpResponse.json(reward('ELIGIBLE'))),
      http.post(`${API}/api/v1/rewards/${REWARD}/redemptions`, () =>
        problem(409, 'INSUFFICIENT_AVAILABLE_BALANCE', 'You do not have enough stamps or points for this reward yet.')));
    const user = userEvent.setup();
    renderAt(`/home/rewards/${REWARD}`);
    await user.click(await screen.findByRole('button', { name: 'Redeem' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('You do not have enough stamps or points');
  });

  it('shows an expired code as expired and offers no code', async () => {
    server.use(http.get(`${API}/api/v1/rewards/me/redemptions/${REDEMPTION}`, () => HttpResponse.json(redemption('EXPIRED', { closedAt: '2026-11-29T10:26:00Z' }))));
    renderAt(`/home/redemptions/${REDEMPTION}`);
    expect(await screen.findByText(/This code expired before it was used/)).toBeInTheDocument();
    expect(screen.queryByRole('region', { name: 'Your code' })).not.toBeInTheDocument();
  });

  it('cancels a code after confirmation', async () => {
    let status = 'ISSUED';
    let cancels = 0;
    server.use(http.get(`${API}/api/v1/rewards/me/redemptions/${REDEMPTION}`, () => HttpResponse.json(redemption(status))),
      http.post(`${API}/api/v1/rewards/me/redemptions/${REDEMPTION}/cancel`, () => { cancels++; status = 'CANCELLED'; return HttpResponse.json(redemption('CANCELLED')); }));
    const user = userEvent.setup();
    renderAt(`/home/redemptions/${REDEMPTION}`);
    await user.click(await screen.findByRole('button', { name: 'Cancel' }));
    expect(cancels).toBe(0);
    await user.click(screen.getByRole('button', { name: 'Yes, cancel' }));
    expect(await screen.findByText(/You cancelled this redemption/)).toBeInTheDocument();
    expect(cancels).toBe(1);
  });

  it('lists notifications with an unread badge and marks them read', async () => {
    let unread = 1;
    const item = () => ({ notificationId: 'n1', businessId: B1, type: 'REWARD_UNLOCKED', rewardId: REWARD, rewardName: 'Free Cappuccino', redemptionId: null,
      createdAt: '2026-11-29T09:00:00Z', readAt: unread ? null : '2026-11-29T09:05:00Z' });
    server.use(http.get(`${API}/api/v1/rewards/me/notifications`, () => HttpResponse.json(notifications([item()], unread))),
      http.post(`${API}/api/v1/rewards/me/notifications/read-all`, () => { unread = 0; return new HttpResponse(null, { status: 204 }); }));
    const user = userEvent.setup();
    renderAt('/home/notifications');
    expect(await screen.findByRole('link', { name: 'Notifications, 1 unread' })).toBeInTheDocument();
    expect(await screen.findByText('You unlocked Free Cappuccino!')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Mark all read' }));
    await waitFor(() => expect(screen.queryByLabelText('Unread')).not.toBeInTheDocument());
  });
});
