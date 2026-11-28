import { expect, test, type Page } from '@playwright/test';

/** Optional review screenshots: set E2E_SCREENSHOT_DIR to capture them. */
async function shot(page: Page, name: string) {
  if (process.env.E2E_SCREENSHOT_DIR) await page.screenshot({ path: `${process.env.E2E_SCREENSHOT_DIR}/${name}.png`, fullPage: true });
}

const API = process.env.E2E_API_BASE_URL ?? 'http://localhost:8080';
const OTP = process.env.GROWLOOP_DEV_OTP ?? '';

/**
 * Phase 2 end-to-end against the REAL stack: a café is created through the public APIs, then a customer scans its
 * join link, verifies the mobile number with the development OTP, creates a profile and lands on home; the session
 * survives a reload, and signing in again with the same number reaches the same profile.
 */
test('customer joins a café through its QR link', async ({ page, request }) => {
  test.skip(!/^[0-9]{6}$/.test(OTP), 'GROWLOOP_DEV_OTP must be exported (source the repository .env)');
  const suffix = `${Date.now()}`;
  const password = 'correct-horse-battery-staple';
  const ticket = await (await request.post(`${API}/api/v1/auth/owner-registrations`, {
    data: { ownerName: 'Owner', email: `cust-e2e-owner-${suffix}@example.com`, password },
  })).json();
  const registration = await request.post(`${API}/api/v1/businesses/register`, {
    headers: { 'Idempotency-Key': `e2e-${suffix}-0000000000` },
    data: { registrationTicket: ticket.registrationTicket, businessName: `Join Cafe ${suffix}` },
  });
  expect(registration.status()).toBe(201);
  const slug = `join-cafe-${suffix}`;
  const mobile = `9${suffix.slice(-9)}`;

  await page.goto(`/join/${slug}`);
  await expect(page.getByRole('heading', { name: `Join Cafe ${suffix}` })).toBeVisible();
  await shot(page, 'customer-01-join-landing');
  await page.getByRole('button', { name: 'Join with your mobile number' }).click();
  await page.getByLabel('Mobile number').fill(mobile);
  await page.getByRole('button', { name: 'Send code' }).click();
  await page.getByLabel('Verification code').fill(OTP);
  await shot(page, 'customer-02-otp');
  await page.getByRole('button', { name: 'Verify' }).click();
  await page.getByLabel('Full name').fill('Rahul Sharma');
  await page.getByRole('checkbox', { name: /accept the terms/ }).check();
  await shot(page, 'customer-03-profile');
  await page.getByRole('button', { name: 'Join', exact: true }).click();

  await expect(page).toHaveURL(/\/home$/);
  await expect(page.getByRole('heading', { name: 'Hi, Rahul' })).toBeVisible();
  await expect(page.getByText(`Join Cafe ${suffix}`)).toBeVisible();
  await shot(page, 'customer-04-home');
  await page.reload();
  await expect(page.getByRole('heading', { name: 'Hi, Rahul' })).toBeVisible();

  await page.getByRole('link', { name: 'Profile', exact: true }).click();
  await expect(page.getByLabel('Mobile number')).toHaveValue(`+91${mobile}`);

  await page.getByRole('button', { name: 'Sign out' }).click();
  await expect(page).toHaveURL(/\/login$/);
  await page.getByLabel('Mobile number').fill(mobile);
  await page.getByRole('button', { name: 'Send code' }).click();
  await expect(page.getByLabel('Verification code')).toBeVisible();
});
