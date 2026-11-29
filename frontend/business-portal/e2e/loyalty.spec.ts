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
 * Phase 4 end-to-end against the REAL stack (Gateway, Identity, Business, Customer, Purchase, Loyalty, Kafka): the owner
 * creates and activates a stamp program in the portal; purchases earn stamps through PurchaseCreated; cancelling posts a
 * reversal; the customer sees the stamp card; a second café runs a points program; cafés and customers stay isolated.
 */
test('loyalty engine: stamps, points, reversal, customer view and isolation', async ({ page, browser, request }) => {
  test.skip(!/^[0-9]{6}$/.test(OTP), 'GROWLOOP_DEV_OTP must be exported (source the repository .env)');
  test.setTimeout(150_000);
  const suffix = `${Date.now()}`;
  const cafe = await createCafe(request, suffix, 'Stamp');
  const staffEmail = `loyal-staff-${suffix}@example.com`;
  await addMember(request, cafe.ownerToken, staffEmail, 'STAFF');
  const staffToken = await login(request, staffEmail);

  // 1–2. The owner creates and activates a stamp program in the portal.
  await signInUi(page, cafe.ownerEmail);
  await page.getByRole('link', { name: 'Loyalty' }).click();
  await page.getByRole('link', { name: 'Create loyalty program' }).click();
  await page.getByLabel('Program name').fill('Coffee Club');
  await page.getByLabel('Minimum purchase (₹)').fill('100');
  await page.getByLabel('Stamps for a reward').fill('5');
  await page.getByRole('button', { name: 'Preview sample purchases' }).click();
  await expect(page.getByText('₹99.00 → below the minimum')).toBeVisible();
  await shot(page, 'phase4-01-create-stamp-program');
  await page.getByRole('button', { name: 'Save' }).click();
  await page.getByRole('button', { name: 'Activate' }).click();
  await page.getByRole('button', { name: 'Yes, activate' }).click();
  await expect(page.getByText(/Program activated/)).toBeVisible();
  await shot(page, 'phase4-02-program-active');

  // 3–6. Qualifying purchases earn one stamp each; a small one earns nothing.
  const mobile = `8${suffix.slice(-9)}`;
  const otpAt = Date.now();
  const customer = await joinCustomer(request, cafe.slug, mobile, `Asha ${suffix}`);
  await expect.poll(() => request.get(`${API}/api/v1/loyalty/accounts/${customer.customerId}`, { headers: bearer(cafe.ownerToken) }).then((r) => r.status()),
    { timeout: 20_000 }).toBe(200);
  const first = await recordPurchase(request, staffToken, customer.customerId, '150.00');
  await expect.poll(() => balance(request, cafe.ownerToken, customer.customerId), { timeout: 20_000 }).toBe(1);
  await recordPurchase(request, staffToken, customer.customerId, '120.00');
  await recordPurchase(request, staffToken, customer.customerId, '99.00');
  await expect.poll(() => balance(request, cafe.ownerToken, customer.customerId), { timeout: 20_000 }).toBe(2);

  // 11–14. Cancelling the first purchase posts a reversal; the original entry stays.
  const cancel = await request.post(`${API}/api/v1/purchases/${first}/cancel`, {
    headers: { ...bearer(cafe.ownerToken), 'Idempotency-Key': key() }, data: { reasonCode: 'ENTERED_IN_ERROR' },
  });
  expect(cancel.status()).toBe(200);
  await expect.poll(() => balance(request, cafe.ownerToken, customer.customerId), { timeout: 20_000 }).toBe(1);
  const ledger = await (await request.get(`${API}/api/v1/loyalty/accounts/${customer.customerId}/transactions?sort=createdAt,asc`,
    { headers: bearer(cafe.ownerToken) })).json();
  expect(ledger.items.map((e: { entryType: string; delta: number }) => `${e.entryType}${e.delta}`)).toEqual(['EARN1', 'EARN1', 'REVERSAL-1']);
  expect(ledger.items[2].sourceId).toBe(first);

  await page.goto(`/app/customers/${customer.customerId}`);
  await expect(page.getByTestId('loyalty-balance')).toHaveText('1 stamp');
  await expect(page.getByText('Stamp reversed')).toBeVisible();
  await shot(page, 'phase4-03-customer-loyalty-business');
  await page.goto('/app/loyalty/activity');
  await expect(page.getByText('Stamp earned').first()).toBeVisible();
  await shot(page, 'phase4-04-loyalty-activity');

  // 7–9. A separate café runs a points program: ₹250 at 10 points per ₹100 = 20 points.
  const pointsCafe = await createCafe(request, suffix, 'Points');
  const program = await json<{ programId: string }>(await request.post(`${API}/api/v1/loyalty/programs`, {
    headers: bearer(pointsCafe.ownerToken),
    data: { name: 'Bean Points', description: null, type: 'POINTS', rewardThreshold: 100, termsAndConditions: null, startsAt: null, endsAt: null,
      earningRule: { kind: 'POINTS_PER_AMOUNT_SPENT', amountStep: '100.00', pointsPerStep: 10, minimumPurchaseAmount: '0.00', currency: 'INR' } },
  }), 201);
  await json(await request.post(`${API}/api/v1/loyalty/programs/${program.programId}/activate`, { headers: bearer(pointsCafe.ownerToken) }), 200);
  const pointsCustomer = await joinCustomer(request, pointsCafe.slug, `7${suffix.slice(-9)}`, `Ravi ${suffix}`);
  await expect.poll(() => request.get(`${API}/api/v1/loyalty/accounts/${pointsCustomer.customerId}`, { headers: bearer(pointsCafe.ownerToken) })
    .then((r) => r.status()), { timeout: 20_000 }).toBe(200);
  await recordPurchase(request, pointsCafe.ownerToken, pointsCustomer.customerId, '250.00');
  await expect.poll(() => balance(request, pointsCafe.ownerToken, pointsCustomer.customerId), { timeout: 20_000 }).toBe(20);

  // 16–17. Isolation: another café and another customer see nothing.
  const cross = await request.get(`${API}/api/v1/loyalty/accounts/${customer.customerId}`, { headers: bearer(pointsCafe.ownerToken) });
  expect((await cross.json()).code).toBe('CUSTOMER_LINK_PENDING');
  expect((await (await request.get(`${API}/api/v1/loyalty/ledger`, { headers: bearer(pointsCafe.ownerToken) })).json()).items
    .every((e: { customerId: string }) => e.customerId !== customer.customerId)).toBe(true);
  expect((await request.get(`${API}/api/v1/loyalty/accounts/${customer.customerId}`, { headers: bearer(pointsCustomer.token) })).status()).toBe(403);
  const otherView = await (await request.get(`${API}/api/v1/loyalty/me`, { headers: bearer(pointsCustomer.token) })).json();
  expect(otherView.loyaltyType).toBe('POINTS');
  expect(otherView.balance).toBe(20);

  // 15. The customer sees their stamp card in the Customer Portal.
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
  await expect(portal.getByTestId('stamp-count')).toHaveText('1 / 5 stamps');
  await expect(portal.getByTestId('next-milestone')).toHaveText('4 stamps to go until 5 stamps.');
  await shot(portal, 'phase4-05-customer-stamp-card');
  await portal.getByRole('link', { name: 'Loyalty', exact: true }).click();
  await expect(portal.getByText('Reversed (purchase cancelled)')).toBeVisible();
  await expect(portal.getByText('1 stamp for every purchase of ₹100.00 or more.')).toBeVisible();
  await shot(portal, 'phase4-06-customer-loyalty-history');
  await customerContext.close();
});
