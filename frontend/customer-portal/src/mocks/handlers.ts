import { http, HttpResponse, type RequestHandler } from 'msw';
import type { ErasureRequest, TokenResponse } from '../lib/api/types';

/**
 * Development/test mock handlers. Added per phase from contract examples (contracts/), and only for
 * endpoints whose backend is not yet implemented or not reachable here. Never imported by production code paths.
 */

/** contracts/customer/openapi.yaml: examples of POST (202) and GET (200) /customers/me/erasure-requests. */
export const erasureRequested: ErasureRequest = {
  erasureRequestId: 'a1b2c3d4-e5f6-4a7b-8c9d-0e1f2a3b4c5d', status: 'REQUESTED', requestedAt: '2026-11-30T09:00:00Z', completedAt: null,
};
export const erasureCompleted: ErasureRequest = { ...erasureRequested, status: 'COMPLETED', completedAt: '2026-11-30T09:00:09Z' };

/** Backend rule (ADR-012): the sign-in behind the token must be at most this old. */
const REAUTH_WINDOW_MS = 10 * 60 * 1000;
let authenticatedAt = Date.now();

/** Makes the next erasure request answer REAUTHENTICATION_REQUIRED, as when the sign-in is older than ten minutes. */
export function expireMockAuthentication(): void {
  authenticatedAt = 0;
}

/** Back to a just-signed-in state. */
export function resetMockAuthentication(): void {
  authenticatedAt = Date.now();
}

const problem = (status: number, code: string, title: string, detail: string) =>
  HttpResponse.json({ type: `https://growloop.example/problems/${code.toLowerCase().replaceAll('_', '-')}`, title, status, detail, code,
    correlationId: '6f1e2d3c-4b5a-4968-8776-655443322110', retryable: false }, { status, headers: { 'Content-Type': 'application/problem+json' } });

export const handlers: RequestHandler[] = [
  http.post('*/api/v1/customers/me/erasure-requests', () =>
    Date.now() - authenticatedAt > REAUTH_WINDOW_MS
      ? problem(403, 'REAUTHENTICATION_REQUIRED', 'Sign in again', 'Confirm your identity again before erasing your account.')
      : HttpResponse.json(erasureRequested, { status: 202 })),
  http.get('*/api/v1/customers/me/erasure-requests/:erasureRequestId', () => HttpResponse.json(erasureCompleted)),

  // Customer OTP (contracts/identity): a successful code counts as a fresh sign-in.
  http.post('*/api/v1/auth/customer/otp/request', () =>
    HttpResponse.json({ otpRequestId: '0d1e2f3a-4b5c-4d6e-8f70-81920a1b2c3d', expiresAt: '2030-01-01T00:00:00Z', resendAvailableAt: '2030-01-01T00:00:00Z' },
      { status: 202 })),
  http.post('*/api/v1/auth/customer/otp/verify', async ({ request }) => {
    const { otp } = (await request.json()) as { otp: string };
    if (otp !== '123456') return problem(400, 'OTP_INVALID', 'Invalid code', 'The code is not valid or has expired.');
    authenticatedAt = Date.now();
    const token: TokenResponse = {
      accessToken: 'mock-access-token', tokenType: 'Bearer', expiresIn: 900, csrfToken: 'mock-csrf', principalType: 'CUSTOMER', role: 'CUSTOMER',
      activeBusinessId: null, requiresBusinessSelection: false, memberships: [],
    };
    return HttpResponse.json(token);
  }),
  http.post('*/api/v1/auth/customer/logout', () => new HttpResponse(null, { status: 204 })),
];
