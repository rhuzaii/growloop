import { defineConfig, devices } from '@playwright/test';

// Foundation for end-to-end tests (Phase 6). Runs against the production build served by `vite preview`.
export default defineConfig({
  testDir: './e2e',
  fullyParallel: true,
  forbidOnly: !!process.env.CI,
  retries: process.env.CI ? 2 : 0,
  reporter: 'list',
  use: { baseURL: 'http://localhost:5174', trace: 'on-first-retry' },
  projects: [{ name: 'chromium', use: { ...devices['Pixel 7'] } }],
  webServer: { command: 'pnpm build && pnpm preview', url: 'http://localhost:5174', reuseExistingServer: !process.env.CI },
});
