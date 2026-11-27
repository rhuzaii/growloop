import { expect, test } from '@playwright/test';

test('application shell renders', async ({ page }) => {
  await page.goto('/');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('GrowLoop Business Portal');
});
