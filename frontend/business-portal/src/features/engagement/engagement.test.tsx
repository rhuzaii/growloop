import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, it } from 'vitest';
import { applyTokenResponse, clearSession } from '../../lib/auth/session';
import { server } from '../../mocks/server';
import { API, renderAt, token } from '../../test/render';
import { goalText } from './engagementFormat';
import { buildMissionRequest, EMPTY_MISSION } from './missionForm';

const MISSION = '5d6e7f80-91a2-4b3c-8d4e-5f6a7b8c9d0e';
const BADGE = '6e7f8091-a2b3-4c4d-9e5f-6a7b8c9d0e1f';
const CUSTOMER = '0b9a7f43-2c1d-4e8a-b6f5-7d3e2a1c9b08';

function signIn(role: 'OWNER' | 'MANAGER' | 'STAFF') {
  applyTokenResponse(token({ role, memberships: [{ businessId: 'b1', businessLabel: 'Coffee House', role }] }) as never);
}
afterEach(() => clearSession());

const problem = (status: number, code: string, detail: string) =>
  HttpResponse.json({ type: 'about:blank', title: code, status, code, detail, correlationId: 'c' }, { status, headers: { 'Content-Type': 'application/problem+json' } });
const layout = () => [http.get(`${API}/api/v1/businesses/me`, () => HttpResponse.json({ businessId: 'b1', name: 'Coffee House' }, { headers: { ETag: '"1"' } }))];
const page = (items: unknown[]) => ({ items, page: 0, size: 20, totalElements: items.length, totalPages: items.length ? 1 : 0 });
const customers = () => http.get(`${API}/api/v1/customers`, () => HttpResponse.json(page([{ customerId: CUSTOMER, fullName: 'Rahul Sharma' }])));

function mission(status: string, extra: Record<string, unknown> = {}) {
  return { missionId: MISSION, businessId: 'b1', name: 'Three-visit week', description: null, category: null, type: 'VISIT_COUNT',
    goals: [{ metric: 'VISIT_COUNT', target: 3, withinDays: null }], minimumPurchaseAmount: '100.00', startsAt: '2026-11-28T18:30:00Z', endsAt: null,
    participation: 'JOIN_REQUIRED', maxParticipants: null, outcome: { kind: 'LOYALTY_BONUS', amount: 2 }, status, everActivated: status !== 'DRAFT',
    participants: 4, completions: 1, etag: '"3"', createdAt: '2026-11-28T09:00:00Z', updatedAt: '2026-11-28T09:00:00Z', ...extra };
}
const summary = { activeMissions: 2, missionsCompleted: 5, participatingCustomers: 7, completionsLast30Days: 5, activeStreaks: 3, badgesUnlocked: 4,
  challengesCompleted: 1, cancelledAfterCompletion: 0,
  recentActivity: [{ achievementId: 'a1', kind: 'BADGE_UNLOCKED', customerId: CUSTOMER, businessId: 'b1', title: 'First Visit', badgeId: BADGE,
    missionId: null, challengeId: null, milestone: null, unlockedAt: '2026-11-29T09:00:00Z' }] };
const settings = { timeZone: 'Asia/Kolkata', streak: { enabled: true, allowedGapDays: 0, milestones: [3, 7, 14], minimumPurchaseAmount: '0.00' },
  etag: '"2"', updatedAt: '2026-11-28T09:00:00Z' };

describe('mission form rules', () => {
  it('builds the contract request in the café time zone and never computes progress', () => {
    const ok = buildMissionRequest({ ...EMPTY_MISSION, name: 'Weekday regular', type: 'COMBINATION', startsOn: '2026-12-01', endsOn: '2026-12-31',
      goals: [{ metric: 'VISIT_COUNT', target: '3', withinDays: '' }, { metric: 'PURCHASE_COUNT', target: '2', withinDays: '7' }], minimum: '150', bonus: '5' });
    expect(ok.errors).toEqual({});
    expect(ok.request).toMatchObject({ type: 'COMBINATION', minimumPurchaseAmount: '150.00', startsAt: '2026-11-30T18:30:00.000Z',
      endsAt: '2026-12-31T18:30:00.000Z', outcome: { kind: 'LOYALTY_BONUS', amount: 5 },
      goals: [{ metric: 'VISIT_COUNT', target: 3, withinDays: null }, { metric: 'PURCHASE_COUNT', target: 2, withinDays: 7 }] });
    const bad = buildMissionRequest({ ...EMPTY_MISSION, name: 'x', type: 'COMBINATION', startsOn: '2026-12-05', endsOn: '2026-12-01', bonus: '0',
      goals: [{ metric: 'VISIT_COUNT', target: '0', withinDays: '' }, { metric: 'VISIT_COUNT', target: '2', withinDays: '' }] });
    expect(Object.keys(bad.errors).sort()).toEqual(['bonus', 'endsOn', 'goal0', 'goals', 'name']);
    expect(bad.request).toBeUndefined();
    expect(buildMissionRequest({ ...EMPTY_MISSION, name: 'No bonus' }).request?.outcome).toEqual({ kind: 'NONE', amount: null });
  });

  it('describes goals in plain words', () => {
    expect(goalText({ metric: 'VISIT_COUNT', target: 1 })).toBe('Visit 1 time');
    expect(goalText({ metric: 'PURCHASE_COUNT', target: 2, withinDays: 7 })).toBe('Make 2 purchases within 7 days');
    expect(goalText({ metric: 'CONSECUTIVE_VISIT_DAYS', target: 5 })).toBe('Visit 5 days in a row');
  });
});

describe('engagement dashboard', () => {
  it('shows server metrics, activity with names, and saves settings with If-Match', async () => {
    signIn('OWNER');
    let ifMatch: string | null = null;
    let sent: Record<string, unknown> | null = null;
    server.use(...layout(), customers(), http.get(`${API}/api/v1/engagement/summary`, () => HttpResponse.json(summary)),
      http.get(`${API}/api/v1/engagement/streaks`, () => HttpResponse.json(page([{ customerId: CUSTOMER, current: 4, longest: 6, lastVisitDate: '2026-11-29', status: 'ACTIVE' }]))),
      http.get(`${API}/api/v1/engagement/settings`, () => HttpResponse.json(settings, { headers: { ETag: '"2"' } })),
      http.put(`${API}/api/v1/engagement/settings`, async ({ request }) => {
        ifMatch = request.headers.get('If-Match'); sent = await request.json() as Record<string, unknown>;
        return HttpResponse.json({ ...settings, etag: '"3"' }, { headers: { ETag: '"3"' } });
      }));
    const user = userEvent.setup();
    renderAt('/app/engagement');
    const metrics = await screen.findByRole('region', { name: 'Engagement metrics' });
    expect(within(metrics).getByText('Active missions').nextSibling).toHaveTextContent('2');
    expect(await screen.findByText(/Rahul Sharma: Badge unlocked/)).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Engagement' })).toBeInTheDocument();
    await user.selectOptions(await screen.findByLabelText('Missed days allowed'), '1');
    await user.click(screen.getByRole('button', { name: 'Save settings' }));
    expect(await screen.findByText(/Settings saved/)).toBeInTheDocument();
    expect(ifMatch).toBe('"2"');
    expect(sent).toMatchObject({ timeZone: 'Asia/Kolkata', streak: { allowedGapDays: 1, milestones: [3, 7, 14] } });
  });

  it('shows the server error for an unknown time zone', async () => {
    signIn('MANAGER');
    server.use(...layout(), customers(), http.get(`${API}/api/v1/engagement/summary`, () => HttpResponse.json({ ...summary, recentActivity: [] })),
      http.get(`${API}/api/v1/engagement/streaks`, () => HttpResponse.json(page([]))),
      http.get(`${API}/api/v1/engagement/settings`, () => HttpResponse.json(settings, { headers: { ETag: '"2"' } })),
      http.put(`${API}/api/v1/engagement/settings`, () => problem(400, 'VALIDATION_ERROR', 'timeZone is not a known time zone.')));
    const user = userEvent.setup();
    renderAt('/app/engagement');
    expect(await screen.findByText('No visit streaks yet.')).toBeInTheDocument();
    const zone = await screen.findByLabelText('Time zone');
    await user.clear(zone);
    await user.type(zone, 'Mars/Olympus');
    await user.click(screen.getByRole('button', { name: 'Save settings' }));
    expect(await screen.findByText('timeZone is not a known time zone.')).toBeInTheDocument();
  });

  it('is not offered to staff', async () => {
    signIn('STAFF');
    server.use(...layout(), http.get(`${API}/api/v1/purchases`, () => HttpResponse.json(page([]))));
    renderAt('/app');
    expect(await screen.findByRole('link', { name: 'Purchases' })).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Engagement' })).not.toBeInTheDocument();
  });
});

describe('missions', () => {
  it('creates a mission from the form and shows the preview', async () => {
    signIn('OWNER');
    let sent: Record<string, unknown> | null = null;
    server.use(...layout(), http.get(`${API}/api/v1/engagement/missions`, () => HttpResponse.json(page([]))),
      http.post(`${API}/api/v1/engagement/missions`, async ({ request }) => { sent = await request.json() as Record<string, unknown>; return HttpResponse.json(mission('DRAFT'), { status: 201 }); }));
    const user = userEvent.setup();
    const router = renderAt('/app/engagement/missions/new');
    await user.type(await screen.findByLabelText('Mission name'), 'Three-visit week');
    await user.type(screen.getByLabelText('Bonus stamps or points on completion (optional)'), '2');
    expect(screen.getByRole('region', { name: 'Preview' })).toHaveTextContent('Three-visit week: Visit 3 times. Reward: 2 bonus stamps or points.');
    await user.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(router.state.location.pathname).toBe('/app/engagement/missions'));
    expect(sent).toMatchObject({ name: 'Three-visit week', type: 'VISIT_COUNT', outcome: { kind: 'LOYALTY_BONUS', amount: 2 } });
    expect(sent).not.toHaveProperty('businessId');
  });

  it('locks goals of an activated mission', async () => {
    signIn('OWNER');
    server.use(...layout(), http.get(`${API}/api/v1/engagement/missions/${MISSION}`, () => HttpResponse.json(mission('ACTIVE'))));
    renderAt(`/app/engagement/missions/${MISSION}/edit`);
    expect(await screen.findByText(/its goals are locked/)).toBeInTheDocument();
    expect(screen.getByLabelText('Mission type')).toBeDisabled();
    expect(screen.getByLabelText('Mission name')).toBeEnabled();
  });

  it('pauses after confirmation and lists participants with progress', async () => {
    signIn('MANAGER');
    let paused = false;
    server.use(...layout(), customers(), http.get(`${API}/api/v1/engagement/missions`, () => HttpResponse.json(page([mission(paused ? 'PAUSED' : 'ACTIVE')]))),
      http.post(`${API}/api/v1/engagement/missions/${MISSION}/pause`, () => { paused = true; return HttpResponse.json(mission('PAUSED')); }),
      http.get(`${API}/api/v1/engagement/missions/${MISSION}/participants`, () => HttpResponse.json(page([{ customerId: CUSTOMER, status: 'COMPLETED',
        progress: { percent: 100, goals: [{ metric: 'VISIT_COUNT', current: 3, target: 3, withinDays: null }] }, joinedAt: '2026-11-28T10:00:00Z',
        completedAt: '2026-11-29T10:00:00Z', outcomeStatus: 'GRANTED', lastProgressAt: '2026-11-29T10:00:00Z' }]))));
    const user = userEvent.setup();
    renderAt('/app/engagement/missions');
    expect(await screen.findByText('Visit 3 times')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Pause' }));
    await user.click(screen.getByRole('button', { name: 'Yes, pause' }));
    expect(await screen.findByText(/Mission paused/)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'View participants' }));
    const table = await screen.findByRole('table', { name: 'Participants of Three-visit week' });
    expect(await within(table).findByText('Rahul Sharma')).toBeInTheDocument();
    expect(within(table).getByText('3/3 (100%)')).toBeInTheDocument();
    expect(within(table).getByText('granted')).toBeInTheDocument();
  });

  it('shows the conflict when activation is refused', async () => {
    signIn('OWNER');
    server.use(...layout(), http.get(`${API}/api/v1/engagement/missions`, () => HttpResponse.json(page([mission('DRAFT')]))),
      http.post(`${API}/api/v1/engagement/missions/${MISSION}/activate`, () => problem(409, 'ENGAGEMENT_INVALID_STATE', 'This mission cannot be activated after its end date.')));
    const user = userEvent.setup();
    renderAt('/app/engagement/missions');
    await user.click(await screen.findByRole('button', { name: 'Activate' }));
    await user.click(screen.getByRole('button', { name: 'Yes, activate' }));
    expect(await screen.findByText('This mission cannot be activated after its end date.')).toBeInTheDocument();
  });

  it('shows the empty state', async () => {
    signIn('OWNER');
    server.use(...layout(), http.get(`${API}/api/v1/engagement/missions`, () => HttpResponse.json(page([]))));
    renderAt('/app/engagement/missions');
    expect(await screen.findByText(/No missions yet/)).toBeInTheDocument();
  });
});

describe('badges', () => {
  it('creates a badge with a preview and activates it', async () => {
    signIn('OWNER');
    let sent: Record<string, unknown> | null = null;
    const badge = { badgeId: BADGE, businessId: 'b1', name: 'First Visit', description: null, category: null, icon: 'CUP',
      condition: { metric: 'VISIT_COUNT', threshold: 1 }, status: 'DRAFT', everActivated: false, unlocks: 0, etag: '"1"',
      createdAt: '2026-11-29T09:00:00Z', updatedAt: '2026-11-29T09:00:00Z' };
    let list: Record<string, unknown>[] = [];
    server.use(...layout(), http.get(`${API}/api/v1/engagement/badges`, () => HttpResponse.json(list)),
      http.post(`${API}/api/v1/engagement/badges`, async ({ request }) => { sent = await request.json() as Record<string, unknown>; list = [badge]; return HttpResponse.json(badge, { status: 201 }); }),
      http.post(`${API}/api/v1/engagement/badges/${BADGE}/activate`, () => { list = [{ ...badge, status: 'ACTIVE', everActivated: true }]; return HttpResponse.json(list[0]); }));
    const user = userEvent.setup();
    renderAt('/app/engagement/badges');
    await user.click(await screen.findByRole('button', { name: 'Create badge' }));
    await user.type(screen.getByLabelText('Badge name'), 'First Visit');
    expect(screen.getByLabelText('Preview')).toHaveTextContent('☕ First Visit: Visits: 1');
    await user.click(screen.getByRole('button', { name: 'Save as draft' }));
    expect(await screen.findByText('☕ First Visit')).toBeInTheDocument();
    expect(sent).toEqual({ name: 'First Visit', description: null, icon: 'CUP', condition: { metric: 'VISIT_COUNT', threshold: 1 } });
    await user.click(screen.getByRole('button', { name: 'Activate' }));
    await user.click(screen.getByRole('button', { name: 'Yes, activate' }));
    expect(await screen.findByRole('button', { name: 'Deactivate' })).toBeInTheDocument();
  });
});
