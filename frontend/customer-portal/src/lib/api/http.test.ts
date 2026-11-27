import { http, HttpResponse } from 'msw';
import { describe, expect, it } from 'vitest';
import { server } from '../../mocks/server';
import { request } from './http';
import { ApiError } from './problem';

const API = 'http://localhost:8080';

describe('request', () => {
  it('sends a correlation id and app header and returns JSON', async () => {
    let seen: Headers | undefined;
    server.use(
      http.get(`${API}/api/v1/ping`, ({ request: req }) => {
        seen = req.headers;
        return HttpResponse.json({ ok: true });
      }),
    );

    await expect(request<{ ok: boolean }>('/api/v1/ping')).resolves.toEqual({ ok: true });
    expect(seen?.get('X-Correlation-Id')).toMatch(/^[0-9a-f-]{36}$/);
    expect(seen?.get('X-GrowLoop-App')).toBe('customer-portal');
  });

  it('turns problem+json responses into ApiError', async () => {
    server.use(
      http.post(`${API}/api/v1/purchases`, () =>
        HttpResponse.json(
          {
            type: 'https://growloop.example/problems/customer-link-pending',
            title: 'Customer is being set up',
            status: 409,
            code: 'CUSTOMER_LINK_PENDING',
            correlationId: '0b9a7f43-2c1d-4e8a-b6f5-7d3e2a1c9b08',
            retryable: true,
          },
          { status: 409, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
    );

    const error = await request('/api/v1/purchases', { method: 'POST', body: {} }).catch((e: unknown) => e);
    expect(error).toBeInstanceOf(ApiError);
    expect(error).toMatchObject({ status: 409, code: 'CUSTOMER_LINK_PENDING', retryable: true });
  });

  it('handles non-JSON errors', async () => {
    server.use(http.get(`${API}/api/v1/down`, () => new HttpResponse('Bad gateway', { status: 502 })));
    await expect(request('/api/v1/down')).rejects.toMatchObject({ status: 502, code: 'HTTP_502', retryable: false });
  });
});
