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

/**
 * Phase 3 end-to-end against the REAL stack (Gateway + Identity, Business, Customer, Purchase; Kafka projection):
 * staff record a purchase in the Business Portal, idempotency prevents a duplicate, staff cannot cancel, owner and
 * manager can, cancelled purchases stay in history, the customer sees their history, and another café sees nothing.
 */
test('purchase management: record, history, duplicates, cancellation and isolation', async ({ page, browser, request }) => {
  test.skip(!/^[0-9]{6}$/.test(OTP), 'GROWLOOP_DEV_OTP must be exported (source the repository .env)');
  test.setTimeout(120_000);
  const suffix = `${Date.now()}`;
  const cafe = await createCafe(request, suffix, 'Brew');
  const staffEmail = `barista-${suffix}@example.com`;
  const managerEmail = `manager-${suffix}@example.com`;
  await addMember(request, cafe.ownerToken, staffEmail, 'STAFF');
  await addMember(request, cafe.ownerToken, managerEmail, 'MANAGER');

  // A customer joins the café with the development OTP (ADR-003).
  const mobile = `9${suffix.slice(-9)}`;
  const otpRequestedAt = Date.now();
  const otp = await json<{ otpRequestId: string }>(await request.post(`${API}/api/v1/auth/customer/otp/request`, { data: { mobileNumber: `+91${mobile}` } }), 202);
  const customerToken = (await json<{ accessToken: string }>(await request.post(`${API}/api/v1/auth/customer/otp/verify`, {
    data: { otpRequestId: otp.otpRequestId, mobileNumber: `+91${mobile}`, otp: OTP },
  }), 200)).accessToken;
  const customerName = `Meera ${suffix}`;
  await json(await request.post(`${API}/api/v1/customers/register`, {
    headers: bearer(customerToken),
    data: { joinSlug: cafe.slug, fullName: customerName, email: null, dateOfBirth: null, termsAccepted: true, termsVersion: '2026-11', marketingConsent: false },
  }), 201);

  // 1. Staff record a purchase in the Business Portal.
  await signInUi(page, staffEmail);
  await page.getByRole('link', { name: 'Purchases' }).click();
  await expect(page.getByText(/You are seeing today's purchases/)).toBeVisible();
  await page.getByRole('button', { name: 'Record purchase' }).click();
  await page.getByLabel('Find customer').fill(customerName.slice(0, 8));
  await page.getByRole('button', { name: new RegExp(customerName) }).click();
  await expect(page.getByText(/\*{6,}\d{4}/)).toBeVisible(); // STAFF see a masked number
  await page.getByLabel('Amount (₹)').fill('250');
  await page.getByRole('button', { name: 'Add item' }).click();
  await page.getByLabel('Item 1 name').fill('Cappuccino');
  await page.getByLabel('Item 1 unit price').fill('150');
  await page.getByRole('button', { name: 'Add item' }).click();
  await page.getByLabel('Item 2 name').fill('Brownie');
  await page.getByLabel('Item 2 unit price').fill('100');
  await shot(page, 'phase3-01-record-purchase');
  await page.getByRole('button', { name: 'Review' }).click();
  await expect(page.getByText('₹250.00')).toBeVisible();
  await shot(page, 'phase3-02-review');
  await page.getByRole('button', { name: 'Confirm and record' }).click();
  await expect(page.getByText('Purchase recorded')).toBeVisible({ timeout: 20_000 });
  await page.getByRole('button', { name: 'View purchase' }).click();
  const purchaseId = (await page.getByTestId('purchase-id').textContent())?.trim() ?? '';
  expect(purchaseId).toMatch(/^[0-9a-f-]{36}$/);
  await expect(page.getByText('Completed')).toBeVisible();
  await expect(page.getByText('You', { exact: true })).toBeVisible();
  // 5a. Staff never see a cancel action.
  await expect(page.getByRole('button', { name: 'Cancel purchase' })).toHaveCount(0);
  await shot(page, 'phase3-03-purchase-details-staff');

  // 2. It appears in the business purchase history (staff: today).
  await page.getByRole('link', { name: 'Back to purchases' }).click();
  await expect(page.getByRole('table').getByText(customerName)).toBeVisible();

  // 4. The same Idempotency-Key and body never create a second purchase.
  const staffToken = await login(request, staffEmail);
  const customerId = (await json<{ customerId: string }>(await request.get(`${API}/api/v1/purchases/${purchaseId}`, { headers: bearer(staffToken) }), 200)).customerId;
  const duplicateKey = key();
  const body = { customerId, currency: 'INR', amount: '80.00', description: 'Masala chai' };
  const first = await request.post(`${API}/api/v1/purchases`, { headers: { ...bearer(staffToken), 'Idempotency-Key': duplicateKey }, data: body });
  const second = await request.post(`${API}/api/v1/purchases`, { headers: { ...bearer(staffToken), 'Idempotency-Key': duplicateKey }, data: body });
  expect(first.status()).toBe(201);
  expect(second.status()).toBe(201);
  expect(second.headers()['idempotent-replayed']).toBe('true');
  const chaiId = (await first.json()).purchaseId as string;
  expect((await second.json()).purchaseId).toBe(chaiId);
  const reused = await request.post(`${API}/api/v1/purchases`, { headers: { ...bearer(staffToken), 'Idempotency-Key': duplicateKey }, data: { ...body, amount: '81.00' } });
  expect(reused.status()).toBe(422);
  expect((await reused.json()).code).toBe('IDEMPOTENCY_KEY_REUSED');

  // 5b. Staff cannot cancel through the API either.
  const staffCancel = await request.post(`${API}/api/v1/purchases/${purchaseId}/cancel`, {
    headers: { ...bearer(staffToken), 'Idempotency-Key': key() }, data: { reasonCode: 'ENTERED_IN_ERROR' },
  });
  expect(staffCancel.status()).toBe(403);

  // 6. The owner cancels in the portal, after confirming.
  const ownerContext = await browser.newContext();
  const owner = await ownerContext.newPage();
  await signInUi(owner, cafe.ownerEmail);
  await owner.goto(`/app/purchases/${purchaseId}`);
  await owner.getByLabel('Reason').selectOption('ENTERED_IN_ERROR');
  await owner.getByRole('button', { name: 'Cancel purchase' }).click();
  await shot(owner, 'phase3-04-cancel-confirm');
  await owner.getByRole('button', { name: 'Yes, cancel purchase' }).click();
  await expect(owner.getByRole('region', { name: 'Cancellation' })).toContainText('Entered in error');
  await shot(owner, 'phase3-05-cancelled');

  // 8. Cancelled purchases remain in history.
  await owner.getByRole('link', { name: 'Back to purchases' }).click();
  await owner.getByLabel('Status').selectOption('CANCELLED');
  await expect(owner.getByRole('table').getByText('₹250.00')).toBeVisible();
  await shot(owner, 'phase3-06-history-cancelled');
  await ownerContext.close();

  // 7. A manager can cancel too; a second cancellation is refused.
  const managerToken = await login(request, managerEmail);
  const managerCancel = await request.post(`${API}/api/v1/purchases/${chaiId}/cancel`, {
    headers: { ...bearer(managerToken), 'Idempotency-Key': key() }, data: { reasonCode: 'OTHER', note: 'Customer changed the order' },
  });
  expect(managerCancel.status()).toBe(200);
  expect((await managerCancel.json()).status).toBe('CANCELLED');
  const twice = await request.post(`${API}/api/v1/purchases/${chaiId}/cancel`, {
    headers: { ...bearer(cafe.ownerToken), 'Idempotency-Key': key() }, data: { reasonCode: 'DUPLICATE' },
  });
  expect((await twice.json()).code).toBe('PURCHASE_ALREADY_CANCELLED');

  // 10. Another café cannot see or cancel these purchases.
  const other = await createCafe(request, suffix, 'Other');
  expect((await request.get(`${API}/api/v1/purchases/${purchaseId}`, { headers: bearer(other.ownerToken) })).status()).toBe(404);
  expect((await (await request.get(`${API}/api/v1/purchases`, { headers: bearer(other.ownerToken) })).json()).totalElements).toBe(0);
  const crossCreate = await request.post(`${API}/api/v1/purchases`, {
    headers: { ...bearer(other.ownerToken), 'Idempotency-Key': key() }, data: { customerId, currency: 'INR', amount: '10.00', description: 'x' },
  });
  expect((await crossCreate.json()).code).toBe('CUSTOMER_LINK_PENDING');

  // 3. The customer sees their own history in the Customer Portal (read-only).
  const reachable = await request.get(CUSTOMER_PORTAL).then((r) => r.ok()).catch(() => false);
  test.skip(!reachable, `Customer Portal not running at ${CUSTOMER_PORTAL}`);
  // Identity suppresses a second code for the same number within 30 s (Phase 2 OTP cooldown); wait it out.
  await page.waitForTimeout(Math.max(0, otpRequestedAt + 31_000 - Date.now()));
  const customerContext = await browser.newContext();
  const customer = await customerContext.newPage();
  await customer.goto(`${CUSTOMER_PORTAL}/login`);
  await customer.getByLabel('Mobile number').fill(mobile);
  await customer.getByRole('button', { name: 'Send code' }).click();
  await customer.getByLabel('Verification code').fill(OTP);
  await customer.getByRole('button', { name: 'Verify' }).click();
  await expect(customer).toHaveURL(/\/home$/);
  await customer.getByRole('link', { name: 'Purchases', exact: true }).click();
  await expect(customer.getByText('₹250.00')).toBeVisible();
  await expect(customer.getByText('₹80.00')).toBeVisible();
  await expect(customer.getByText('Cancelled')).toHaveCount(2);
  await expect(customer.getByRole('button', { name: /cancel|record/i })).toHaveCount(0);
  await shot(customer, 'phase3-07-customer-history');
  await customerContext.close();
});
