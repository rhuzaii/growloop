import { expect, test, type APIRequestContext, type Page } from '@playwright/test';

/** Optional review screenshots: set E2E_SCREENSHOT_DIR to capture them. */
async function shot(page: Page, name: string) {
  if (process.env.E2E_SCREENSHOT_DIR) await page.screenshot({ path: `${process.env.E2E_SCREENSHOT_DIR}/${name}.png`, fullPage: true });
}

const API = process.env.E2E_API_BASE_URL ?? 'http://localhost:8080';
const CUSTOMER_PORTAL = process.env.E2E_CUSTOMER_PORTAL_URL ?? 'http://localhost:5174';
const OTP = process.env.GROWLOOP_DEV_OTP ?? '';
const PASSWORD = 'correct-horse-battery-staple';

const key = () => crypto.randomUUID();
const bearer = (token: string) => ({ Authorization: `Bearer ${token}` });

async function json<T>(response: { json(): Promise<unknown>; status(): number }, expected: number): Promise<T> {
  expect(response.status()).toBe(expected);
  return (await response.json()) as T;
}

async function login(request: APIRequestContext, email: string): Promise<string> {
  return (await json<{ accessToken: string }>(await request.post(`${API}/api/v1/auth/login`, { data: { email, password: PASSWORD } }), 200)).accessToken;
}

async function createCafe(request: APIRequestContext, suffix: string, label: string) {
  const ownerEmail = `${label}-owner-${suffix}@example.com`;
  const ticket = await json<{ registrationTicket: string }>(await request.post(`${API}/api/v1/auth/owner-registrations`, {
    data: { ownerName: `${label} Owner`, email: ownerEmail, password: PASSWORD },
  }), 201);
  const registration = await request.post(`${API}/api/v1/businesses/register`, {
    headers: { 'Idempotency-Key': key() }, data: { registrationTicket: ticket.registrationTicket, businessName: `${label} Cafe ${suffix}` },
  });
  expect(registration.status()).toBe(201);
  return { ownerEmail, ownerToken: await login(request, ownerEmail), slug: `${label.toLowerCase()}-cafe-${suffix}` };
}

async function addStaff(request: APIRequestContext, ownerToken: string, email: string) {
  const member = await json<{ staffId: string }>(await request.post(`${API}/api/v1/staff`, {
    headers: { ...bearer(ownerToken), 'Idempotency-Key': key() }, data: { email, displayName: `Staff ${email.split('@')[0]}`, role: 'STAFF' },
  }), 202);
  await expect.poll(async () => (await (await request.get(`${API}/api/v1/staff/${member.staffId}`, { headers: bearer(ownerToken) })).json()).userId,
    { timeout: 20_000 }).not.toBeNull();
  const code = await json<{ activationCode: string }>(await request.post(`${API}/api/v1/staff/${member.staffId}/activation-code`,
    { headers: bearer(ownerToken) }), 200);
  expect((await request.post(`${API}/api/v1/auth/staff-activations`, { data: { email, activationCode: code.activationCode, password: PASSWORD } })).status())
    .toBe(204);
}

async function signInUi(page: Page, email: string) {
  await page.goto('/login');
  await page.getByLabel('Email').fill(email);
  await page.getByLabel('Password').fill(PASSWORD);
  await page.getByRole('button', { name: 'Sign in' }).click();
  await expect(page).toHaveURL(/\/app$/);
}

async function recordPurchase(request: APIRequestContext, staffToken: string, customerId: string, amount: string): Promise<string> {
  const r = await request.post(`${API}/api/v1/purchases`, {
    headers: { ...bearer(staffToken), 'Idempotency-Key': key() }, data: { customerId, currency: 'INR', amount, description: 'E2E purchase' },
  });
  expect(r.status()).toBe(201);
  return (await r.json()).purchaseId as string;
}

async function joinCustomer(request: APIRequestContext, slug: string, mobile: string, name: string): Promise<{ token: string; customerId: string }> {
  const otp = await json<{ otpRequestId: string }>(await request.post(`${API}/api/v1/auth/customer/otp/request`, { data: { mobileNumber: `+91${mobile}` } }), 202);
  const token = (await json<{ accessToken: string }>(await request.post(`${API}/api/v1/auth/customer/otp/verify`, {
    data: { otpRequestId: otp.otpRequestId, mobileNumber: `+91${mobile}`, otp: OTP },
  }), 200)).accessToken;
  const joined = await request.post(`${API}/api/v1/customers/register`, {
    headers: bearer(token),
    data: { joinSlug: slug, fullName: name, email: null, dateOfBirth: null, termsAccepted: true, termsVersion: '2026-11', marketingConsent: false },
  });
  expect([200, 201]).toContain(joined.status());
  return { token, customerId: (await joined.json()).customerId as string };
}

/**
 * Phase 6 end-to-end against the REAL stack (Gateway, Identity, Business, Customer, Purchase, Loyalty, Rewards, Engagement, Kafka):
 * the owner creates and activates a join-required mission with a bonus in the portal and a badge; the customer joins it in
 * the Customer Portal; two purchases complete it exactly once; Loyalty posts one BONUS entry; the badge unlocks; another
 * café cannot see the mission; a cancellation after completion keeps the completion and is counted for the business.
 */
test('engagement: mission join, progress from purchases, single completion and bonus, badge, isolation, cancellation', async ({ page, browser, request }) => {
  test.skip(!/^[0-9]{6}$/.test(OTP), 'GROWLOOP_DEV_OTP must be exported (source the repository .env)');
  test.setTimeout(240_000);
  const suffix = `${Date.now()}`;
  const cafe = await createCafe(request, suffix, 'Engage');
  const staffEmail = `engage-staff-${suffix}@example.com`;
  await addStaff(request, cafe.ownerToken, staffEmail);
  const staffToken = await login(request, staffEmail);
  const program = await json<{ programId: string }>(await request.post(`${API}/api/v1/loyalty/programs`, {
    headers: bearer(cafe.ownerToken),
    data: { name: 'Coffee Club', description: null, type: 'STAMPS', rewardThreshold: 10, termsAndConditions: null, startsAt: null, endsAt: null,
      earningRule: { kind: 'ONE_STAMP_PER_ELIGIBLE_PURCHASE', minimumPurchaseAmount: '100.00', currency: 'INR' } },
  }), 201);
  await json(await request.post(`${API}/api/v1/loyalty/programs/${program.programId}/activate`, { headers: bearer(cafe.ownerToken) }), 200);

  // 1–3. The owner creates a two-purchase mission with a 2-stamp bonus in the portal and activates it.
  await signInUi(page, cafe.ownerEmail);
  await page.getByRole('link', { name: 'Engagement' }).click();
  await expect(page.getByRole('region', { name: 'Engagement metrics' })).toBeVisible();
  await page.getByRole('link', { name: 'Missions' }).click();
  await page.getByRole('link', { name: 'Create mission' }).click();
  await page.getByLabel('Mission name').fill('Two-coffee start');
  await page.getByLabel('Mission type').selectOption({ label: 'Make a number of purchases' });
  await page.getByLabel('Target').fill('2');
  await page.getByLabel('Minimum purchase that counts (₹)').fill('100');
  await page.getByLabel('Bonus stamps or points on completion (optional)').fill('2');
  await expect(page.getByRole('region', { name: 'Preview' })).toHaveText(
    'Two-coffee start: Make 2 purchases (purchases of ₹100.00 or more). Reward: 2 bonus stamps or points.');
  await shot(page, 'phase6-01-create-mission');
  await page.getByRole('button', { name: 'Save' }).click();
  const card = page.getByRole('region', { name: 'Two-coffee start' });
  await card.getByRole('button', { name: 'Activate' }).click();
  await card.getByRole('button', { name: 'Yes, activate' }).click();
  await expect(card.getByText(/Mission active/)).toBeVisible();
  await shot(page, 'phase6-02-mission-active');
  const missionId = (await (await request.get(`${API}/api/v1/engagement/missions?status=ACTIVE`, { headers: bearer(cafe.ownerToken) })).json())
    .items[0].missionId as string;

  // 14. A first-visit badge.
  const badge = await json<{ badgeId: string }>(await request.post(`${API}/api/v1/engagement/badges`, {
    headers: bearer(cafe.ownerToken), data: { name: 'First Visit', description: null, category: null, icon: 'CUP', condition: { metric: 'VISIT_COUNT', threshold: 1 } },
  }), 201);
  await json(await request.post(`${API}/api/v1/engagement/badges/${badge.badgeId}/activate`, { headers: bearer(cafe.ownerToken) }), 200);

  // 4–5. The customer sees the mission in the Customer Portal and joins it.
  const reachable = await request.get(CUSTOMER_PORTAL).then((r) => r.ok()).catch(() => false);
  test.skip(!reachable, `Customer Portal not running at ${CUSTOMER_PORTAL}`);
  const mobile = `9${suffix.slice(-9)}`;
  const otpAt = Date.now();
  const customer = await joinCustomer(request, cafe.slug, mobile, `Neha ${suffix}`);
  await page.waitForTimeout(Math.max(0, otpAt + 31_000 - Date.now())); // OTP cooldown (Phase 2)
  const customerContext = await browser.newContext();
  const portal = await customerContext.newPage();
  await portal.goto(`${CUSTOMER_PORTAL}/login`);
  await portal.getByLabel('Mobile number').fill(mobile);
  await portal.getByRole('button', { name: 'Send code' }).click();
  await portal.getByLabel('Verification code').fill(OTP);
  await portal.getByRole('button', { name: 'Verify' }).click();
  await expect(portal).toHaveURL(/\/home$/);
  await portal.getByRole('link', { name: 'Progress' }).click();
  const mission = portal.getByRole('article', { name: 'Two-coffee start' }).first();
  await expect(mission).toContainText('Make 2 purchases');
  await shot(portal, 'phase6-03-customer-mission');
  await mission.getByRole('button', { name: 'Join mission' }).click();
  await expect(mission.getByText('0 of 2 purchases')).toBeVisible();

  // 6–10. Two qualifying purchases complete the mission once; Loyalty posts exactly one BONUS entry.
  const first = await recordPurchase(request, staffToken, customer.customerId, '150.00');
  await expect.poll(async () => (await (await request.get(`${API}/api/v1/engagement/me/missions/${missionId}`, { headers: bearer(customer.token) })).json())
    .progress.percent, { timeout: 20_000 }).toBe(50);
  await recordPurchase(request, staffToken, customer.customerId, '50.00'); // below the minimum: does not count
  await recordPurchase(request, staffToken, customer.customerId, '150.00');
  await expect.poll(async () => (await (await request.get(`${API}/api/v1/engagement/me/missions/${missionId}`, { headers: bearer(customer.token) })).json())
    .outcomeStatus, { timeout: 30_000 }).toBe('GRANTED');
  const ledger = await (await request.get(`${API}/api/v1/loyalty/accounts/${customer.customerId}/transactions?sort=createdAt,asc`,
    { headers: bearer(cafe.ownerToken) })).json();
  expect(ledger.items.filter((e: { entryType: string }) => e.entryType === 'BONUS').map((e: { delta: number }) => e.delta)).toEqual([2]);
  expect((await (await request.get(`${API}/api/v1/loyalty/accounts/${customer.customerId}`, { headers: bearer(cafe.ownerToken) })).json()).balance).toBe(4);

  // 14–16. The customer sees the completion, the bonus, the badge and the achievements.
  await portal.reload();
  await expect(portal.getByRole('region', { name: 'Completed missions' }).getByText('Bonus added to your card')).toBeVisible();
  await expect(portal.getByRole('list', { name: 'Badge collection' })).toContainText('Unlocked');
  await expect(portal.getByRole('list', { name: 'Achievement history' })).toContainText('Mission completed: Two-coffee start');
  await expect(portal.getByRole('list', { name: 'Achievement history' })).toContainText('Badge unlocked: First Visit');
  await shot(portal, 'phase6-04-customer-progress');

  // 17. The business sees the participant and the summary.
  await page.goto('/app/engagement/missions');
  await card.getByRole('button', { name: 'View participants' }).click();
  const participants = card.getByRole('table', { name: 'Participants of Two-coffee start' });
  await expect(participants).toContainText(`Neha ${suffix}`);
  await expect(participants).toContainText('2/2 (100%)');
  await expect(participants).toContainText('granted');
  await shot(page, 'phase6-05-business-participants');

  // 18. Another café cannot see or change the mission.
  const other = await createCafe(request, suffix, 'Elsewhere');
  const foreign = await request.get(`${API}/api/v1/engagement/missions/${missionId}`, { headers: bearer(other.ownerToken) });
  expect(foreign.status()).toBe(404);
  expect((await foreign.json()).code).toBe('MISSION_NOT_FOUND');
  expect((await request.post(`${API}/api/v1/engagement/missions/${missionId}/pause`, { headers: bearer(other.ownerToken) })).status()).toBe(404);

  // 19. Cancelling a purchase after completion keeps the completion and the bonus, and is counted for the business.
  await json(await request.post(`${API}/api/v1/purchases/${first}/cancel`, {
    headers: { ...bearer(cafe.ownerToken), 'Idempotency-Key': key() }, data: { reasonCode: 'ENTERED_IN_ERROR' },
  }), 200);
  await expect.poll(async () => (await (await request.get(`${API}/api/v1/engagement/summary`, { headers: bearer(cafe.ownerToken) })).json())
    .cancelledAfterCompletion, { timeout: 20_000 }).toBe(1);
  const after = await (await request.get(`${API}/api/v1/engagement/me/missions/${missionId}`, { headers: bearer(customer.token) })).json();
  expect(after.status).toBe('COMPLETED');
  await page.goto('/app/engagement');
  await expect(page.getByRole('region', { name: 'Engagement metrics' })).toContainText('Cancelled after completion');
  await shot(page, 'phase6-06-business-summary');
  await customerContext.close();
});
