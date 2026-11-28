import { expect, test, type Page } from '@playwright/test';

/** Optional review screenshots: set E2E_SCREENSHOT_DIR to capture them. */
async function shot(page: Page, name: string) {
  if (process.env.E2E_SCREENSHOT_DIR) await page.screenshot({ path: `${process.env.E2E_SCREENSHOT_DIR}/${name}.png`, fullPage: true });
}

/**
 * Phase 2 end-to-end against the REAL stack (Gateway :8080 + Identity, Business, Customer services).
 * Owner registers a café, sees the QR join link, adds a staff member and issues an activation code; the staff
 * member activates and signs in with the STAFF role; the owner's session survives a reload (refresh cookie).
 */
test('owner onboarding, staff activation and staff sign-in', async ({ page, browser }) => {
  const suffix = `${Date.now()}`;
  const ownerEmail = `owner-${suffix}@example.com`;
  const staffEmail = `barista-${suffix}@example.com`;
  const password = 'correct-horse-battery-staple';

  await page.goto('/register');
  await page.getByLabel('Your name').fill('Asha Rao');
  await page.getByLabel('Email').fill(ownerEmail);
  await page.getByLabel('Password', { exact: true }).fill(password);
  await page.getByLabel('Confirm password').fill(password);
  await page.getByLabel('Café name').fill(`E2E Cafe ${suffix}`);
  await shot(page, 'business-01-register');
  await page.getByRole('button', { name: 'Create café' }).click();

  await expect(page).toHaveURL(/\/app$/, { timeout: 30_000 });
  await expect(page.getByRole('heading', { name: `E2E Cafe ${suffix}` })).toBeVisible();
  await expect(page.getByLabel('Your role')).toHaveText('OWNER');
  await expect(page.getByTestId('join-url')).toContainText(`/join/e2e-cafe-${suffix}`);
  await expect(page.getByAltText('QR code for the customer join link')).toBeVisible();
  await shot(page, 'business-02-dashboard-qr');

  // Session restore after reload uses the HttpOnly refresh cookie + CSRF token.
  await page.reload();
  await expect(page.getByLabel('Your role')).toHaveText('OWNER');

  await page.getByRole('link', { name: 'Staff' }).click();
  await page.getByLabel('Name').fill('Ravi');
  await page.getByLabel('Email').fill(staffEmail);
  await page.getByRole('button', { name: 'Add staff member' }).click();
  const row = page.getByRole('row', { name: new RegExp(staffEmail) });
  await expect(row).toContainText('pending activation');
  await row.getByRole('button', { name: 'Activation code' }).click();
  const code = (await page.getByTestId('activation-code').textContent())?.trim() ?? '';
  expect(code).toMatch(/^[0-9A-Z]{5}-[0-9A-Z]{5}$/);
  await shot(page, 'business-03-staff-activation-code');

  const staffContext = await browser.newContext();
  const staff = await staffContext.newPage();
  await staff.goto('/activate');
  await staff.getByLabel('Email').fill(staffEmail);
  await staff.getByLabel('Activation code').fill(code);
  await staff.getByLabel('New password').fill(password);
  await staff.getByLabel('Confirm password').fill(password);
  await staff.getByRole('button', { name: 'Activate account' }).click();
  await expect(staff.getByText('Your account is ready.')).toBeVisible();
  await staff.getByRole('link', { name: 'Sign in' }).click();
  await staff.getByLabel('Email').fill(staffEmail);
  await staff.getByLabel('Password').fill(password);
  await staff.getByRole('button', { name: 'Sign in' }).click();
  await expect(staff).toHaveURL(/\/app$/);
  await expect(staff.getByLabel('Your role')).toHaveText('STAFF');
  await expect(staff.getByRole('link', { name: 'Staff' })).toHaveCount(0);
  await shot(staff, 'business-04-staff-signed-in');
  await staffContext.close();

  await page.reload();
  await expect(page.getByRole('row', { name: new RegExp(staffEmail) })).toContainText('active');

  await page.getByRole('button', { name: 'Sign out' }).click();
  await expect(page).toHaveURL(/\/login$/);
  await page.goto('/app');
  await expect(page).toHaveURL(/\/login$/);
});
