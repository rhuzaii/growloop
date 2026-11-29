import { screen, within } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { applyTokenResponse, clearSession } from '../../lib/auth/session';
import { rememberCafe } from '../../lib/cafes';
import { server } from '../../mocks/server';
import { API, renderAt, token } from '../../test/render';
import { pendingRetry } from './retryPolicy';

const B1 = '1c2d3e4f-5a6b-4c7d-8e9f-0a1b2c3d4e5f';
const profile = { customerId: 'c1', fullName: 'Meera Iyer', mobileNumber: '+919812345678', email: null, dateOfBirth: null, registeredAt: '2026-11-28T10:02:00Z',
  memberships: [{ businessId: B1, membershipStatus: 'ACTIVE', joinedAt: '2026-11-28T10:02:00Z' }] };
const stamps = { businessId: B1, programId: 'p1', programName: 'Coffee Club', programStatus: 'ACTIVE', loyaltyType: 'STAMPS', balance: 3, availableBalance: 3,
  rewardThreshold: 5, progress: { current: 3, target: 5, remaining: 2, percent: 60 },
  earningRule: { kind: 'ONE_STAMP_PER_ELIGIBLE_PURCHASE', minimumPurchaseAmount: '100.00', currency: 'INR' } };
const points = { ...stamps, programName: 'Bean Points', loyaltyType: 'POINTS', balance: 70, availableBalance: 70, rewardThreshold: 100,
  progress: { current: 70, target: 100, remaining: 30, percent: 70 },
  earningRule: { kind: 'POINTS_PER_AMOUNT_SPENT', amountStep: '100.00', pointsPerStep: 10, minimumPurchaseAmount: '0.00', currency: 'INR' } };
const entry = (n: number, type: string, delta: number, balanceAfter: number, loyaltyType = 'STAMPS') => ({ entryId: `e${n}`, entryType: type, loyaltyType, delta,
  balanceAfter, sourceType: 'PURCHASE', sourceId: `p${n}`, reason: null, createdAt: '2026-11-28T10:15:00Z' });
const problem = (status: number, code: string, retryable = false) => HttpResponse.json({ type: 'about:blank', title: code, status, code, correlationId: 'c', retryable },
  { status, headers: { 'Content-Type': 'application/problem+json' } });

beforeEach(() => {
  applyTokenResponse(token() as never);
  rememberCafe({ businessId: B1, name: 'Coffee House', joinSlug: 'coffee-house' });
  pendingRetry.delayMs = 0;
  pendingRetry.attempts = 5;
});
afterEach(() => {
  clearSession();
  localStorage.clear();
});

describe('customer loyalty', () => {
  it('shows a stamp card with progress and the next milestone on the home page', async () => {
    server.use(http.get(`${API}/api/v1/customers/me`, () => HttpResponse.json(profile)), http.get(`${API}/api/v1/loyalty/me`, () => HttpResponse.json(stamps)));
    renderAt('/home');
    expect(await screen.findByTestId('stamp-count')).toHaveTextContent('3 / 5 stamps');
    expect(screen.getByRole('list', { name: 'Stamp card: 3 of 5 stamps' })).toBeInTheDocument();
    expect(screen.getByTestId('next-milestone')).toHaveTextContent('2 stamps to go until 5 stamps.');
    expect(screen.getByRole('link', { name: 'Loyalty details and history' })).toHaveAttribute('href', `/home/loyalty?cafe=${B1}`);
  });

  it('shows a points dashboard with history including reversals', async () => {
    server.use(http.get(`${API}/api/v1/customers/me`, () => HttpResponse.json(profile)),
      http.get(`${API}/api/v1/loyalty/me`, () => HttpResponse.json(points)),
      http.get(`${API}/api/v1/loyalty/programs/active`, () => HttpResponse.json({ programId: 'p1', businessId: B1, name: 'Bean Points', description: null, type: 'POINTS',
        earningRule: points.earningRule, rewardThreshold: 100, termsAndConditions: null, startsAt: null, endsAt: null })),
      http.get(`${API}/api/v1/loyalty/me/transactions`, () => HttpResponse.json({ businessId: B1, page: 0, size: 20, totalElements: 2, totalPages: 1,
        items: [entry(2, 'REVERSAL', -20, 70, 'POINTS'), entry(1, 'EARN', 20, 90, 'POINTS')] })));
    renderAt('/home/loyalty');
    expect(await screen.findByTestId('points-balance')).toHaveTextContent('70 points');
    expect(screen.getByRole('progressbar', { name: 'Progress to your reward' })).toHaveAttribute('aria-valuenow', '70');
    expect(screen.getByText('10 points for every ₹100.00 you spend.')).toBeInTheDocument();
    const activity = await screen.findByRole('list', { name: 'Loyalty activity' });
    expect(within(activity).getByText('Reversed (purchase cancelled)')).toBeInTheDocument();
    expect(within(activity).getByText('-20 points')).toBeInTheDocument();
    expect(within(activity).getByText('+20 points')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /redeem|adjust/i })).not.toBeInTheDocument();
  });

  it('explains a café without a loyalty program', async () => {
    server.use(http.get(`${API}/api/v1/customers/me`, () => HttpResponse.json(profile)), http.get(`${API}/api/v1/loyalty/me`, () => problem(404, 'NO_LOYALTY_PROGRAM')));
    renderAt('/home');
    expect(await screen.findByText('This café has no loyalty program yet.')).toBeInTheDocument();
  });

  it('retries while a new membership is being set up', async () => {
    let calls = 0;
    server.use(http.get(`${API}/api/v1/customers/me`, () => HttpResponse.json(profile)),
      http.get(`${API}/api/v1/loyalty/me`, () => (++calls < 3 ? problem(409, 'CUSTOMER_LINK_PENDING', true) : HttpResponse.json(stamps))));
    renderAt('/home');
    expect(await screen.findByTestId('stamp-count')).toHaveTextContent('3 / 5 stamps');
    expect(calls).toBe(3);
  });

  it('shows a paused program and a negative balance honestly', async () => {
    server.use(http.get(`${API}/api/v1/customers/me`, () => HttpResponse.json(profile)),
      http.get(`${API}/api/v1/loyalty/me`, () => HttpResponse.json({ ...points, programStatus: 'INACTIVE', balance: -10, availableBalance: -10,
        progress: { current: 0, target: 100, remaining: 100, percent: 0 } })));
    renderAt('/home');
    expect(await screen.findByText('Earning is paused by the café. Your balance is kept.')).toBeInTheDocument();
    expect(screen.getByTestId('points-balance')).toHaveTextContent('-10 points');
    expect(screen.getByText(/below zero after a cancelled purchase/)).toBeInTheDocument();
  });

  it('reaching the target says so', async () => {
    server.use(http.get(`${API}/api/v1/customers/me`, () => HttpResponse.json(profile)),
      http.get(`${API}/api/v1/loyalty/me`, () => HttpResponse.json({ ...stamps, balance: 5, availableBalance: 5, progress: { current: 5, target: 5, remaining: 0, percent: 100 } })));
    renderAt('/home');
    expect(await screen.findByTestId('next-milestone')).toHaveTextContent('You have reached 5 stamps');
  });
});
