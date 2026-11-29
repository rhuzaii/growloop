import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, it } from 'vitest';
import { applyTokenResponse } from '../../lib/auth/session';
import { rememberCafe } from '../../lib/cafes';
import { server } from '../../mocks/server';
import { API, renderAt, token } from '../../test/render';
import { goalText } from './engagementLabels';

const B1 = '1c2d3e4f-5a6b-4c7d-8e9f-0a1b2c3d4e5f';
const MISSION = '5d6e7f80-91a2-4b3c-8d4e-5f6a7b8c9d0e';
const profile = { customerId: 'c1', fullName: 'Meera Iyer', mobileNumber: '+919812345678', email: null, dateOfBirth: null, registeredAt: '2026-11-28T10:02:00Z',
  memberships: [{ businessId: B1, membershipStatus: 'ACTIVE', joinedAt: '2026-11-28T10:02:00Z' }] };
const page = (items: unknown[]) => ({ items, page: 0, size: 50, totalElements: items.length, totalPages: items.length ? 1 : 0 });
const problem = (status: number, code: string, detail: string) => HttpResponse.json({ type: 'about:blank', title: code, status, code, detail,
  correlationId: 'c' }, { status, headers: { 'Content-Type': 'application/problem+json' } });

function mission(status: 'NOT_JOINED' | 'IN_PROGRESS' | 'COMPLETED', extra: Record<string, unknown> = {}) {
  const current = status === 'COMPLETED' ? 3 : status === 'IN_PROGRESS' ? 2 : 0;
  return { missionId: MISSION, businessId: B1, name: 'Three-visit week', description: 'Visit us three times', category: null, type: 'VISIT_COUNT',
    goals: [{ metric: 'VISIT_COUNT', target: 3, withinDays: null }], minimumPurchaseAmount: '100.00', startsAt: '2026-11-28T18:30:00Z', endsAt: null,
    participation: 'JOIN_REQUIRED', outcome: { kind: 'LOYALTY_BONUS', amount: 2 }, missionStatus: 'ACTIVE', joined: status !== 'NOT_JOINED',
    joinable: status === 'NOT_JOINED', status, progress: { percent: Math.floor((100 * current) / 3), goals: [{ metric: 'VISIT_COUNT', target: 3, current }] },
    joinedAt: status === 'NOT_JOINED' ? null : '2026-11-29T09:00:00Z', completedAt: status === 'COMPLETED' ? '2026-11-29T11:00:00Z' : null,
    outcomeStatus: status === 'COMPLETED' ? 'GRANTED' : 'NONE', ...extra };
}
const streak = { enabled: true, current: 4, longest: 6, lastVisitDate: '2026-11-29', startedOn: '2026-11-26', status: 'ACTIVE', today: '2026-11-29',
  nextMilestone: 7, milestonesReached: [3], recentVisitDays: ['2026-11-26', '2026-11-27', '2026-11-28', '2026-11-29'], allowedGapDays: 0 };
const badges = [
  { badgeId: 'b-1', name: 'First Visit', description: null, category: null, icon: 'CUP', condition: { metric: 'VISIT_COUNT', threshold: 1 },
    unlocked: true, unlockedAt: '2026-11-26T10:00:00Z', current: 1 },
  { badgeId: 'b-2', name: 'Regular', description: null, category: null, icon: 'STAR', condition: { metric: 'PURCHASE_COUNT', threshold: 10 },
    unlocked: false, unlockedAt: null, current: 4 },
];
const achievement = { achievementId: 'a1', kind: 'BADGE_UNLOCKED', customerId: 'c1', businessId: B1, title: 'First Visit', badgeId: 'b-1', missionId: null,
  challengeId: null, milestone: null, unlockedAt: '2026-11-26T10:00:00Z' };

function engagement(available: unknown[], completed: unknown[] = []) {
  return [
    http.get(`${API}/api/v1/engagement/me/streak`, () => HttpResponse.json(streak)),
    http.get(`${API}/api/v1/engagement/me/missions`, ({ request }) =>
      HttpResponse.json(new URL(request.url).searchParams.get('view') === 'COMPLETED' ? completed : available)),
    http.get(`${API}/api/v1/engagement/me/challenges`, () => HttpResponse.json([])),
    http.get(`${API}/api/v1/engagement/me/badges`, () => HttpResponse.json(badges)),
    http.get(`${API}/api/v1/engagement/me/achievements`, () => HttpResponse.json(page([achievement]))),
  ];
}

beforeEach(() => {
  applyTokenResponse(token() as never);
  rememberCafe({ businessId: B1, name: 'Coffee House', joinSlug: 'coffee-house' });
  server.use(http.get(`${API}/api/v1/customers/me`, () => HttpResponse.json(profile)),
    http.get(`${API}/api/v1/rewards/me/notifications`, () => HttpResponse.json({ ...page([]), unreadCount: 0 })));
});

describe('progress page', () => {
  it('shows the streak, badges and achievements exactly as the server computed them', async () => {
    server.use(...engagement([mission('IN_PROGRESS')]));
    renderAt('/home/progress');
    expect(await screen.findByLabelText('Current streak')).toHaveTextContent('4');
    expect(screen.getByLabelText('Longest streak')).toHaveTextContent('6');
    expect(screen.getByText(/Next milestone: 7 days/)).toBeInTheDocument();
    expect(screen.getByLabelText('2026-11-29: visited')).toBeInTheDocument();
    expect(screen.getByLabelText('2026-11-25: no visit')).toBeInTheDocument();
    const collection = await screen.findByRole('list', { name: 'Badge collection' });
    expect(within(collection).getByText(/Locked: 4 of 10 purchases/)).toBeInTheDocument();
    expect(within(collection).getByText(/Unlocked/)).toBeInTheDocument();
    expect(await screen.findByText('Badge unlocked: First Visit')).toBeInTheDocument();
    expect(await screen.findByRole('progressbar', { name: 'Three-visit week progress' })).toHaveAttribute('aria-valuenow', '66');
    expect(screen.getByText('2 of 3 visits')).toBeInTheDocument();
  });

  it('joins a mission and shows progress afterwards', async () => {
    let joined = false;
    server.use(...engagement([]));
    server.use(
      http.get(`${API}/api/v1/engagement/me/missions`, () => HttpResponse.json([mission(joined ? 'IN_PROGRESS' : 'NOT_JOINED', joined ? { progress: { percent: 0, goals: [{ metric: 'VISIT_COUNT', target: 3, current: 0 }] } } : {})])),
      http.post(`${API}/api/v1/engagement/me/missions/${MISSION}/join`, () => { joined = true; return HttpResponse.json(mission('IN_PROGRESS')); }));
    const user = userEvent.setup();
    renderAt('/home/progress');
    const [join] = await screen.findAllByRole('button', { name: 'Join mission' });
    await user.click(join as HTMLElement);
    expect((await screen.findAllByText('0 of 3 visits')).length).toBeGreaterThan(0);
  });

  it('shows the reason when joining is refused', async () => {
    server.use(...engagement([mission('NOT_JOINED')], []),
      http.post(`${API}/api/v1/engagement/me/missions/${MISSION}/join`, () => problem(409, 'MISSION_FULL', 'This mission is full.')));
    const user = userEvent.setup();
    renderAt('/home/progress');
    await user.click(await screen.findByRole('button', { name: 'Join mission' }));
    expect(await screen.findByText('This mission is full.')).toBeInTheDocument();
  });

  it('shows completed missions with the bonus status and empty states', async () => {
    server.use(...engagement([], [mission('COMPLETED')]));
    server.use(http.get(`${API}/api/v1/engagement/me/badges`, () => HttpResponse.json([])));
    renderAt('/home/progress');
    expect(await screen.findByText('No missions right now. Check back soon.')).toBeInTheDocument();
    expect(await screen.findByText('Bonus added to your card')).toBeInTheDocument();
    expect(screen.getByText('This café has no badges yet.')).toBeInTheDocument();
  });

  it('shows an error when engagement cannot be loaded', async () => {
    server.use(...engagement([]));
    server.use(http.get(`${API}/api/v1/engagement/me/streak`, () => problem(403, 'CUSTOMER_MEMBERSHIP_NOT_ACTIVE', 'Your membership at this café is not active.')));
    renderAt('/home/progress');
    expect(await screen.findByText('Your membership at this café is not active.')).toBeInTheDocument();
  });
});

describe('mission detail and home summary', () => {
  it('shows a mission with its rules', async () => {
    server.use(http.get(`${API}/api/v1/engagement/me/missions/${MISSION}`, () => HttpResponse.json(mission('IN_PROGRESS'))));
    renderAt(`/home/missions/${MISSION}`);
    expect(await screen.findByText('Visit us three times')).toBeInTheDocument();
    expect(screen.getByText('Only visits after you join count.')).toBeInTheDocument();
    expect(screen.getByText('Purchases of ₹100.00 or more count')).toBeInTheDocument();
  });

  it('summarises progress on the home page', async () => {
    server.use(http.get(`${API}/api/v1/loyalty/me`, () => problem(404, 'LOYALTY_ACCOUNT_NOT_FOUND', 'No card yet.')),
      http.get(`${API}/api/v1/engagement/me`, () => HttpResponse.json({ businessId: B1, activeMissions: [mission('IN_PROGRESS')], streak,
        badgesUnlocked: 1, badgesTotal: 2, recentAchievements: [achievement] })));
    renderAt('/home');
    const summary = await screen.findByRole('region', { name: 'Your progress' });
    expect(summary).toHaveTextContent('4-day streak');
    expect(summary).toHaveTextContent('1 of 2 badges');
    expect(summary).toHaveTextContent('Three-visit week: 66%');
    await waitFor(() => expect(screen.getByRole('link', { name: 'Progress' })).toBeInTheDocument());
  });

  it('describes goals in plain words', () => {
    expect(goalText({ metric: 'PURCHASE_COUNT', target: 1, withinDays: 7 })).toBe('Make 1 purchase within 7 days');
    expect(goalText({ metric: 'LOYALTY_EARNED', target: 10 })).toBe('Earn 10 stamps or points');
  });
});
