import { config } from '../config';
import { ApiError, type ProblemDetails } from './problem';

const CORRELATION_HEADER = 'X-Correlation-Id';

export interface RequestOptions extends Omit<RequestInit, 'body'> {
  body?: unknown;
}

/**
 * Typed JSON client for the Gateway. Every request carries a fresh X-Correlation-Id; every non-2xx response
 * becomes an {@link ApiError} built from application/problem+json (04 §3). Feature modules wrap this per contract.
 */
export async function request<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const headers = new Headers(options.headers);
  headers.set('Accept', 'application/json, application/problem+json');
  headers.set('X-GrowLoop-App', 'business-portal');
  if (!headers.has(CORRELATION_HEADER)) {
    headers.set(CORRELATION_HEADER, crypto.randomUUID());
  }
  let body: BodyInit | undefined;
  if (options.body !== undefined) {
    headers.set('Content-Type', 'application/json');
    body = JSON.stringify(options.body);
  }

  const response = await fetch(`${config.apiBaseUrl}${path}`, { ...options, headers, body: body ?? null });
  const correlationId = response.headers.get(CORRELATION_HEADER) ?? headers.get(CORRELATION_HEADER) ?? undefined;

  if (!response.ok) {
    const contentType = response.headers.get('Content-Type') ?? '';
    const problem = contentType.includes('json') ? ((await response.json()) as ProblemDetails) : undefined;
    throw new ApiError(response.status, problem, correlationId);
  }
  if (response.status === 204) {
    return undefined as T;
  }
  return (await response.json()) as T;
}
