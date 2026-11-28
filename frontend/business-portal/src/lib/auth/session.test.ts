import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, it } from 'vitest';
import { server } from '../../mocks/server';
import { API, token } from '../../test/render';
import { request } from '../api/http';
import { applyTokenResponse, clearSession, getSession, refreshSession } from './session';

afterEach(() => clearSession());

describe('session', () => {
  it('refreshes once for concurrent callers and keeps the access token in memory only', async () => {
    let calls = 0;
    server.use(http.post(`${API}/api/v1/auth/refresh`, ({ request: req }) => {
      calls++;
      expect(req.headers.get('X-CSRF-Token')).toBe('csrf-1');
      return HttpResponse.json(token({ accessToken: 'access-2', csrfToken: 'csrf-2' }));
    }));
    applyTokenResponse(token() as never);
    const results = await Promise.all([refreshSession(), refreshSession(), refreshSession()]);
    expect(results).toEqual([true, true, true]);
    expect(calls).toBe(1);
    expect(getSession().accessToken).toBe('access-2');
    expect(localStorage.getItem('gl_csrf_staff')).toBe('csrf-2');
    expect(JSON.stringify(localStorage)).not.toContain('access-2');
  });

  it('clears the session when refresh is rejected', async () => {
    server.use(http.post(`${API}/api/v1/auth/refresh`, () =>
      HttpResponse.json({ code: 'SESSION_REVOKED', status: 401, title: 't', type: 'about:blank', correlationId: 'c' }, { status: 401 })));
    applyTokenResponse(token() as never);
    expect(await refreshSession()).toBe(false);
    expect(getSession().status).toBe('anonymous');
    expect(localStorage.getItem('gl_csrf_staff')).toBeNull();
  });

  it('retries an authenticated request once after refreshing an expired access token', async () => {
    server.use(
      http.get(`${API}/api/v1/businesses/me`, ({ request: req }) =>
        req.headers.get('Authorization') === 'Bearer access-2'
          ? HttpResponse.json({ name: 'Coffee House' })
          : HttpResponse.json({ code: 'UNAUTHENTICATED' }, { status: 401, headers: { 'Content-Type': 'application/problem+json' } })),
      http.post(`${API}/api/v1/auth/refresh`, () => HttpResponse.json(token({ accessToken: 'access-2' }))),
    );
    applyTokenResponse(token() as never);
    await expect(request<{ name: string }>('/api/v1/businesses/me')).resolves.toEqual({ name: 'Coffee House' });
  });
});
