import { QueryClientProvider } from '@tanstack/react-query';
import { render } from '@testing-library/react';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { createQueryClient } from '../app/queryClient';
import { routes } from '../app/routes';

/** Renders the real route tree at a path; returns the router to assert navigation. */
export function renderAt(path: string) {
  const router = createMemoryRouter(routes, { initialEntries: [path] });
  render(
    <QueryClientProvider client={createQueryClient()}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  );
  return router;
}

export const API = 'http://localhost:8080';

export function token(overrides: Record<string, unknown> = {}) {
  return {
    accessToken: 'access-1', tokenType: 'Bearer', expiresIn: 900, csrfToken: 'csrf-1', principalType: 'STAFF',
    activeBusinessId: 'b1', role: 'OWNER', requiresBusinessSelection: false,
    memberships: [{ businessId: 'b1', businessLabel: 'Coffee House', role: 'OWNER' }], ...overrides,
  };
}
