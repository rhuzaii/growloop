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

/** A café with an owner, created through the public APIs. */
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

/** Adds and activates a team member through the Business and Identity APIs. */
async function addMember(request: APIRequestContext, ownerToken: string, email: string, role: 'MANAGER' | 'STAFF') {
  const member = await json<{ staffId: string }>(await request.post(`${API}/api/v1/staff`, {
    headers: { ...bearer(ownerToken), 'Idempotency-Key': key() }, data: { email, displayName: `${role} ${email.split('@')[0]}`, role },
  }), 202);
  await expect.poll(async () => (await (await request.get(`${API}/api/v1/staff/${member.staffId}`, { headers: bearer(ownerToken) })).json()).userId,
    { timeout: 20_000 }).not.toBeNull();
  const code = await json<{ activationCode: string }>(await request.post(`${API}/api/v1/staff/${member.staffId}/activation-code`,
    { headers: bearer(ownerToken) }), 200);
  const activated = await request.post(`${API}/api/v1/auth/staff-activations`, { data: { email, activationCode: code.activationCode, password: PASSWORD } });
  expect(activated.status()).toBe(204);
}

async function signInUi(page: Page, email: string) {
  await page.goto('/login');
  await page.getByLabel('Email').fill(email);
  await page.getByLabel('Password').fill(PASSWORD);
  await page.getByRole('button', { name: 'Sign in' }).click();
  await expect(page).toHaveURL(/\/app$/);
}

/** Records a purchase through the API as a staff member and returns its ID. */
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

async function balance(request: APIRequestContext, ownerToken: string, customerId: string): Promise<number> {
  const r = await request.get(`${API}/api/v1/loyalty/accounts/${customerId}`, { headers: bearer(ownerToken) });
  return r.ok() ? ((await r.json()).balance as number) : -999;
}

/**
 * Phase 5 end-to-end against the REAL stack (Gateway, Identity, Business, Customer, Purchase, Loyalty, Rewards, Kafka):
 * the owner creates and activates a reward in the portal; five purchases unlock it; the customer redeems it in the
 * Customer Portal and gets an 8-character code; another café cannot verify that code; staff verify and confirm it;
 * Loyalty debits once; the redemption is REDEEMED and the same code is rejected afterwards.
 */
test('rewards: unlock, redeem with a code, staff verification, single debit, isolation', async ({ page, browser, request }) => {
  test.skip(!/^[0-9]{6}$/.test(OTP), 'GROWLOOP_DEV_OTP must be exported (source the repository .env)');
  test.setTimeout(240_000);
  const suffix = `${Date.now()}`;
  const cafe = await createCafe(request, suffix, 'Reward');
  const staffEmail = `reward-staff-${suffix}@example.com`;
  await addMember(request, cafe.ownerToken, staffEmail, 'STAFF');
  const staffToken = await login(request, staffEmail);
  const program = await json<{ programId: string }>(await request.post(`${API}/api/v1/loyalty/programs`, {
    headers: bearer(cafe.ownerToken),
    data: { name: 'Coffee Club', description: null, type: 'STAMPS', rewardThreshold: 5, termsAndConditions: null, startsAt: null, endsAt: null,
      earningRule: { kind: 'ONE_STAMP_PER_ELIGIBLE_PURCHASE', minimumPurchaseAmount: '100.00', currency: 'INR' } },
  }), 201);
  await json(await request.post(`${API}/api/v1/loyalty/programs/${program.programId}/activate`, { headers: bearer(cafe.ownerToken) }), 200);

  // 1, 3, 4. The owner creates a free-coffee reward in the portal and activates it.
  await signInUi(page, cafe.ownerEmail);
  await page.getByRole('link', { name: 'Rewards' }).click();
  await page.getByRole('link', { name: 'Create reward' }).click();
  await page.getByLabel('Reward name').fill('Free Cappuccino');
  await page.getByLabel('Description (optional)').fill('One regular cappuccino');
  await page.getByLabel('Stamps needed').fill('5');
  await expect(page.getByRole('region', { name: 'Summary' })).toHaveText('Free Cappuccino: Free item for 5 stamps.');
  await shot(page, 'phase5-01-create-reward');
  await page.getByRole('button', { name: 'Save' }).click();
  const card = page.getByRole('region', { name: 'Free Cappuccino' });
  await card.getByRole('button', { name: 'Activate' }).click();
  await card.getByRole('button', { name: 'Yes, activate' }).click();
  await expect(card.getByText(/Reward activated/)).toBeVisible();
  await shot(page, 'phase5-02-reward-active');
  const rewardId = (await (await request.get(`${API}/api/v1/rewards?status=ACTIVE`, { headers: bearer(cafe.ownerToken) })).json()).items[0].rewardId as string;

  // 5–7. Five qualifying purchases unlock the reward (RewardUnlocked) and it appears in the customer's wallet.
  const mobile = `9${suffix.slice(-9)}`;
  const otpAt = Date.now();
  const customer = await joinCustomer(request, cafe.slug, mobile, `Rahul ${suffix}`);
  await expect.poll(() => request.get(`${API}/api/v1/loyalty/accounts/${customer.customerId}`, { headers: bearer(cafe.ownerToken) }).then((r) => r.status()),
    { timeout: 20_000 }).toBe(200);
  for (let i = 0; i < 5; i++) await recordPurchase(request, staffToken, customer.customerId, '150.00');
  await expect.poll(() => balance(request, cafe.ownerToken, customer.customerId), { timeout: 20_000 }).toBe(5);
  await expect.poll(async () => (await (await request.get(`${API}/api/v1/rewards/me/unlocks?status=AVAILABLE`, { headers: bearer(customer.token) }))
    .json()).totalElements, { timeout: 20_000 }).toBe(1);

  // 8–9. The customer redeems in the Customer Portal and gets an 8-character code.
  const reachable = await request.get(CUSTOMER_PORTAL).then((r) => r.ok()).catch(() => false);
  test.skip(!reachable, `Customer Portal not running at ${CUSTOMER_PORTAL}`);
  await page.waitForTimeout(Math.max(0, otpAt + 31_000 - Date.now())); // OTP cooldown (Phase 2)
  const customerContext = await browser.newContext();
  const portal = await customerContext.newPage();
  await portal.goto(`${CUSTOMER_PORTAL}/login`);
  await portal.getByLabel('Mobile number').fill(mobile);
  await portal.getByRole('button', { name: 'Send code' }).click();
  await portal.getByLabel('Verification code').fill(OTP);
  await portal.getByRole('button', { name: 'Verify' }).click();
  await expect(portal).toHaveURL(/\/home$/);
  await portal.getByRole('link', { name: 'Rewards', exact: true }).click();
  await expect(portal.getByRole('list', { name: 'My rewards' })).toContainText('Unlocked');
  await expect(portal.getByRole('list', { name: 'Available rewards' })).toContainText('You can redeem this now');
  await shot(portal, 'phase5-03-customer-wallet');
  await portal.getByRole('link', { name: /Free Cappuccino/ }).first().click();
  await portal.getByRole('button', { name: 'Redeem' }).click();
  const codeRegion = portal.getByRole('region', { name: 'Your code' });
  await expect(codeRegion).toBeVisible();
  const code = (await codeRegion.locator('p.font-mono').textContent())?.trim() ?? '';
  expect(code).toMatch(/^[0-9A-HJKMNP-TV-Z]{4}-[0-9A-HJKMNP-TV-Z]{4}$/);
  await expect(codeRegion.getByText(/Expires in 1[45]:\d\d/)).toBeVisible();
  await shot(portal, 'phase5-04-customer-code');
  await expect.poll(() => request.get(`${API}/api/v1/loyalty/accounts/${customer.customerId}`, { headers: bearer(cafe.ownerToken) })
    .then(async (r) => (await r.json()).heldBalance), { timeout: 10_000 }).toBe(5);

  // 16. Another café cannot verify the code (it behaves exactly like an unknown code).
  const other = await createCafe(request, suffix, 'Other');
  const foreign = await request.post(`${API}/api/v1/rewards/redemptions/verify`, { headers: bearer(other.ownerToken), data: { code } });
  expect(foreign.status()).toBe(404);
  expect((await foreign.json()).code).toBe('REDEMPTION_CODE_INVALID');

  // 10–13. Staff verify and confirm in the Business Portal; Loyalty debits once; the redemption is REDEEMED.
  const staffContext = await browser.newContext({ baseURL: 'http://localhost:5173' });
  const staffPage = await staffContext.newPage();
  await signInUi(staffPage, staffEmail);
  await staffPage.getByRole('link', { name: 'Redeem' }).click();
  await staffPage.getByLabel('Redemption code').fill(code.toLowerCase().replace('-', ''));
  await staffPage.getByRole('button', { name: 'Check code' }).click();
  const checked = staffPage.getByRole('region', { name: 'Code checked' });
  await expect(checked.getByText(`Rahul ${suffix}`)).toBeVisible();
  await expect(checked.getByText('Free Cappuccino')).toBeVisible();
  await shot(staffPage, 'phase5-05-staff-verified');
  await checked.getByRole('button', { name: 'Confirm redemption' }).click();
  await expect(staffPage.getByText(/You can now give the reward/)).toBeVisible();
  await shot(staffPage, 'phase5-06-staff-redeemed');
  await expect.poll(() => balance(request, cafe.ownerToken, customer.customerId), { timeout: 20_000 }).toBe(0);
  const ledger = await (await request.get(`${API}/api/v1/loyalty/accounts/${customer.customerId}/transactions?sort=createdAt,asc`,
    { headers: bearer(cafe.ownerToken) })).json();
  expect(ledger.items.filter((e: { entryType: string }) => e.entryType === 'REDEEM').map((e: { delta: number }) => e.delta)).toEqual([-5]);
  await expect(portal.getByText(/Enjoy! Redeemed/)).toBeVisible({ timeout: 10_000 });
  await shot(portal, 'phase5-07-customer-redeemed');

  // 15. The same code cannot be used again; 18. history stays available.
  const again = await request.post(`${API}/api/v1/rewards/redemptions/verify`, { headers: bearer(staffToken), data: { code } });
  expect((await again.json()).code).toBe('REDEMPTION_ALREADY_REDEEMED');
  const history = await (await request.get(`${API}/api/v1/rewards/redemptions?rewardId=${rewardId}`, { headers: bearer(cafe.ownerToken) })).json();
  expect(history.items.map((r: { status: string }) => r.status)).toEqual(['REDEEMED']);
  await page.goto(`/app/rewards/redemptions/${history.items[0].redemptionId}`);
  await expect(page.getByRole('list', { name: 'Redemption history' })).toContainText('Processing → Redeemed');
  await shot(page, 'phase5-08-redemption-history');
  await staffContext.close();
  await customerContext.close();
});
