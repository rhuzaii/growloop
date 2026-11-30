import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { getSession, applyTokenResponse, clearSession } from '../../lib/auth/session';
import { expireMockAuthentication, erasureRequested, resetMockAuthentication } from '../../mocks/handlers';
import { server } from '../../mocks/server';
import { API, renderAt, token } from '../../test/render';

const profile = {
  customerId: 'c1', fullName: 'Rahul Sharma', mobileNumber: '+919876543210', email: null, dateOfBirth: null, registeredAt: '2026-11-28T10:02:00Z',
  memberships: [{ businessId: 'b1', membershipStatus: 'ACTIVE', joinedAt: '2026-11-28T10:02:00Z' }],
};
const problem = (status: number, code: string, detail = 'Something happened.') =>
  HttpResponse.json({ type: 'about:blank', title: code, status, code, detail, correlationId: 'c' },
    { status, headers: { 'Content-Type': 'application/problem+json' } });

function signedInArea() {
  return [
    http.get(`${API}/api/v1/customers/me`, () => HttpResponse.json(profile)),
    http.get(`${API}/api/v1/customers/me/preferences`, () => HttpResponse.json({ marketingConsent: false, updatedAt: '2026-11-28T10:02:00Z' })),
    http.get(`${API}/api/v1/rewards/me/notifications`, () => HttpResponse.json({ items: [], page: 0, size: 50, totalElements: 0, totalPages: 0, unreadCount: 0 })),
  ];
}

beforeEach(() => {
  applyTokenResponse(token() as never);
  resetMockAuthentication();
});
afterEach(() => {
  clearSession();
  localStorage.clear();
});

async function typeConfirmation(user: ReturnType<typeof userEvent.setup>, text = 'DELETE') {
  await user.type(await screen.findByLabelText('Type DELETE to confirm'), text);
}

describe('profile', () => {
  it('links to the deletion page from a "Delete account" section', async () => {
    server.use(...signedInArea());
    renderAt('/home/profile');
    const link = await screen.findByRole('link', { name: /delete my account/i });
    expect(link).toHaveAttribute('href', '/home/profile/delete');
  });
});

describe('account deletion page', () => {
  it('explains what is deleted and kept, and starts with the button disabled', async () => {
    server.use(...signedInArea());
    renderAt('/home/profile/delete');
    expect(await screen.findByRole('heading', { name: 'Delete your account', level: 2 })).toHaveFocus();
    expect(screen.getByText('This cannot be undone.')).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'What we delete' })).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'What we keep' })).toBeInTheDocument();
    expect(screen.getByText(/will not be able to sign in with this number/i)).toBeInTheDocument();
    expect(screen.getByText(/purchase, stamp or points and reward records/i)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Delete my account' })).toBeDisabled();
    expect(screen.getByRole('link', { name: 'Keep my account' })).toHaveAttribute('href', '/home/profile');
  });

  it('keeps the button disabled until exactly DELETE is typed, and never sends anything before that', async () => {
    let posts = 0;
    server.use(...signedInArea(), http.post(`${API}/api/v1/customers/me/erasure-requests`, () => {
      posts += 1;
      return HttpResponse.json(erasureRequested, { status: 202 });
    }));
    const user = userEvent.setup();
    renderAt('/home/profile/delete');
    const button = await screen.findByRole('button', { name: 'Delete my account' });
    const field = screen.getByLabelText('Type DELETE to confirm');
    for (const wrong of ['delete', 'DELET', 'DELETE it', 'Delete']) {
      await user.clear(field);
      await user.type(field, wrong);
      expect(button).toBeDisabled();
    }
    await user.type(field, '{Enter}'); // Enter in the form must not submit either
    expect(posts).toBe(0);
    await user.clear(field);
    await user.type(field, 'DELETE');
    expect(button).toBeEnabled();
  });

  it('sends the request, signs the customer out and shows the confirmation without sign-in', async () => {
    const calls: { body: unknown; auth: string | null }[] = [];
    let loggedOut = 0;
    server.use(...signedInArea(),
      http.post(`${API}/api/v1/customers/me/erasure-requests`, async ({ request }) => {
        calls.push({ body: await request.json(), auth: request.headers.get('Authorization') });
        return HttpResponse.json(erasureRequested, { status: 202 });
      }),
      http.post(`${API}/api/v1/auth/customer/logout`, () => {
        loggedOut += 1;
        return new HttpResponse(null, { status: 204 });
      }));
    localStorage.setItem('gl_cafes', JSON.stringify([{ businessId: 'b1', name: 'Coffee House', joinSlug: 'coffee-house' }]));
    const user = userEvent.setup();
    const router = renderAt('/home/profile/delete');
    await typeConfirmation(user);
    await user.click(screen.getByRole('button', { name: 'Delete my account' }));

    expect(await screen.findByRole('heading', { name: 'We received your request' })).toHaveFocus();
    expect(router.state.location.pathname).toBe('/account-deleted');
    expect(screen.getByText(erasureRequested.erasureRequestId)).toBeInTheDocument();
    expect(calls).toEqual([{ body: { confirm: true }, auth: 'Bearer access-1' }]);
    // Signed out: no session, the logout call was made, and what this device remembered is gone.
    await waitFor(() => expect(getSession().status).toBe('anonymous'));
    await waitFor(() => expect(loggedOut).toBe(1));
    expect(localStorage.getItem('gl_cafes')).toBeNull();
    // The final screen stays put (it needs no sign-in) and offers no way back into the account.
    expect(screen.queryByRole('navigation', { name: 'Main' })).not.toBeInTheDocument();
    expect(router.state.location.pathname).toBe('/account-deleted');
  });

  it('shows a clear error, keeps the form usable and stays signed in when the request fails', async () => {
    server.use(...signedInArea(), http.post(`${API}/api/v1/customers/me/erasure-requests`, () => problem(500, 'INTERNAL_ERROR')));
    const user = userEvent.setup();
    const router = renderAt('/home/profile/delete');
    await typeConfirmation(user);
    await user.click(screen.getByRole('button', { name: 'Delete my account' }));

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('temporarily unavailable');
    expect(screen.getByLabelText('Type DELETE to confirm')).toHaveValue('DELETE');
    expect(screen.getByRole('button', { name: 'Delete my account' })).toBeEnabled();
    expect(router.state.location.pathname).toBe('/home/profile/delete');
    expect(getSession().status).toBe('authenticated');
  });

  it('shows "Deleting…" and blocks a second submit while the request runs', async () => {
    let posts = 0;
    let release: () => void = () => undefined;
    const gate = new Promise<void>((resolve) => { release = resolve; });
    server.use(...signedInArea(), http.post(`${API}/api/v1/customers/me/erasure-requests`, async () => {
      posts += 1;
      await gate;
      return HttpResponse.json(erasureRequested, { status: 202 });
    }));
    const user = userEvent.setup();
    renderAt('/home/profile/delete');
    await typeConfirmation(user);
    await user.click(screen.getByRole('button', { name: 'Delete my account' }));
    const busy = await screen.findByRole('button', { name: 'Deleting…' });
    expect(busy).toBeDisabled();
    await user.type(screen.getByLabelText('Type DELETE to confirm'), '{Enter}');
    release();
    await screen.findByRole('heading', { name: 'We received your request' });
    await waitFor(() => expect(getSession().status).toBe('anonymous')); // the sign-out runs after the page shows
    expect(posts).toBe(1);
  });
});

describe('re-authentication', () => {
  it('asks for a new code when the API requires a recent sign-in, then retries once with the new token', async () => {
    expireMockAuthentication();
    const posts: (string | null)[] = [];
    const sent: string[] = [];
    server.use(...signedInArea(),
      http.post(`${API}/api/v1/customers/me/erasure-requests`, ({ request }) => {
        posts.push(request.headers.get('Authorization'));
        return posts.length === 1 ? problem(403, 'REAUTHENTICATION_REQUIRED', 'Confirm your identity again before erasing your account.')
          : HttpResponse.json(erasureRequested, { status: 202 });
      }),
      http.post(`${API}/api/v1/auth/customer/otp/request`, async ({ request }) => {
        sent.push(((await request.json()) as { mobileNumber: string }).mobileNumber);
        return HttpResponse.json({ otpRequestId: 'r1', expiresAt: '2030-01-01T00:00:00Z', resendAvailableAt: '2030-01-01T00:00:00Z' }, { status: 202 });
      }),
      http.post(`${API}/api/v1/auth/customer/otp/verify`, () => HttpResponse.json(token({ accessToken: 'access-2' }))));
    const user = userEvent.setup();
    const router = renderAt('/home/profile/delete');
    await typeConfirmation(user);
    await user.click(screen.getByRole('button', { name: 'Delete my account' }));

    const dialog = await screen.findByRole('dialog', { name: 'Confirm it is you' });
    expect(dialog).toHaveAttribute('aria-modal', 'true');
    // The code goes to the customer's own number, which is shown masked and cannot be edited.
    expect(within(dialog).getByText(/\*{6}3210/)).toBeInTheDocument();
    expect(within(dialog).queryByLabelText('Mobile number')).not.toBeInTheDocument();
    await user.click(within(dialog).getByRole('button', { name: 'Send code' }));
    await user.type(await within(dialog).findByLabelText('Verification code'), '123456');
    await user.click(within(dialog).getByRole('button', { name: 'Verify' }));

    expect(await screen.findByRole('heading', { name: 'We received your request' })).toBeInTheDocument();
    expect(sent).toEqual(['+919876543210']);
    expect(posts).toEqual(['Bearer access-1', 'Bearer access-2']); // retried exactly once, with the fresh token
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(router.state.location.pathname).toBe('/account-deleted');
    await waitFor(() => expect(getSession().status).toBe('anonymous')); // the sign-out runs after the page shows
  });

  it('retries only once: a second REAUTHENTICATION_REQUIRED is shown as an error', async () => {
    let posts = 0;
    server.use(...signedInArea(),
      http.post(`${API}/api/v1/customers/me/erasure-requests`, () => {
        posts += 1;
        return problem(403, 'REAUTHENTICATION_REQUIRED', 'Confirm your identity again before erasing your account.');
      }),
      http.post(`${API}/api/v1/auth/customer/otp/request`, () =>
        HttpResponse.json({ otpRequestId: 'r1', expiresAt: '2030-01-01T00:00:00Z', resendAvailableAt: '2030-01-01T00:00:00Z' }, { status: 202 })),
      http.post(`${API}/api/v1/auth/customer/otp/verify`, () => HttpResponse.json(token({ accessToken: 'access-2' }))));
    const user = userEvent.setup();
    renderAt('/home/profile/delete');
    await typeConfirmation(user);
    await user.click(screen.getByRole('button', { name: 'Delete my account' }));
    const dialog = await screen.findByRole('dialog');
    await user.click(within(dialog).getByRole('button', { name: 'Send code' }));
    await user.type(await within(dialog).findByLabelText('Verification code'), '123456');
    await user.click(within(dialog).getByRole('button', { name: 'Verify' }));

    expect(await screen.findByRole('alert')).toHaveTextContent('Confirm your identity again');
    expect(posts).toBe(2);
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('keeps the dialog open on a wrong code and shows the error', async () => {
    expireMockAuthentication();
    server.use(...signedInArea());
    const user = userEvent.setup();
    renderAt('/home/profile/delete');
    await typeConfirmation(user);
    await user.click(screen.getByRole('button', { name: 'Delete my account' }));
    const dialog = await screen.findByRole('dialog');
    await user.click(within(dialog).getByRole('button', { name: 'Send code' }));
    await user.type(await within(dialog).findByLabelText('Verification code'), '000000');
    await user.click(within(dialog).getByRole('button', { name: 'Verify' }));
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('not valid or has expired');
    expect(screen.getByRole('dialog')).toBeInTheDocument();
  });

  it('cancelling the dialog (button or Escape) gives up: the error is shown, nothing is deleted, the customer stays signed in', async () => {
    expireMockAuthentication();
    let posts = 0;
    server.use(...signedInArea(), http.post(`${API}/api/v1/customers/me/erasure-requests`, () => {
      posts += 1;
      return problem(403, 'REAUTHENTICATION_REQUIRED', 'Confirm your identity again before erasing your account.');
    }));
    const user = userEvent.setup();
    const router = renderAt('/home/profile/delete');
    await typeConfirmation(user);
    const submit = screen.getByRole('button', { name: 'Delete my account' });
    await user.click(submit);
    const dialog = await screen.findByRole('dialog');
    // Keyboard users land inside the dialog.
    await waitFor(() => expect(dialog).toContainElement(document.activeElement as HTMLElement));
    await user.keyboard('{Escape}');

    expect(await screen.findByRole('alert')).toHaveTextContent('Confirm your identity again');
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(posts).toBe(1);
    expect(getSession().status).toBe('authenticated');
    expect(router.state.location.pathname).toBe('/home/profile/delete');

    // And the button on the dialog works too.
    await user.click(submit);
    await user.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  });
});
