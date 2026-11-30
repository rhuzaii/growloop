import { requestReauth } from '../auth/reauth';
import { getSession, refreshSession } from '../auth/session';
import { config } from '../config';
import { ApiError, type ProblemDetails } from './problem';

const CORRELATION_HEADER = 'X-Correlation-Id';

export interface RequestOptions extends Omit<RequestInit, 'body'> {
  body?: unknown;
  /** Attach the access token and retry once after a refresh on 401 (default true). */
  auth?: boolean;
}

/**
 * Typed JSON client for the Gateway (04 §12). Every request carries a fresh X-Correlation-Id; non-2xx responses
 * become an {@link ApiError} from application/problem+json; cookies are only sent to /api/v1/auth (refresh/logout).
 */
export async function request<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const response = await send(path, options);
  if (response.status === 401 && options.auth !== false && getSession().accessToken) {
    if (await refreshSession()) {
      return parse<T>(await send(path, options));
    }
  }
  // A recent sign-in is required (ADR-012): ask for a new code, then retry once with the fresh token.
  if (options.auth !== false && (await needsReauthentication(response)) && (await requestReauth())) {
    return parse<T>(await send(path, options));
  }
  return parse<T>(response);
}

/** `403 REAUTHENTICATION_REQUIRED`: the action needs a sign-in from the last few minutes. */
async function needsReauthentication(response: Response): Promise<boolean> {
  if (response.status !== 403) return false;
  try {
    return ((await response.clone().json()) as ProblemDetails).code === 'REAUTHENTICATION_REQUIRED';
  } catch {
    return false;
  }
}

async function send(path: string, options: RequestOptions): Promise<Response> {
  const headers = new Headers(options.headers);
  headers.set('Accept', 'application/json, application/problem+json');
  headers.set('X-GrowLoop-App', 'customer-portal');
  if (!headers.has(CORRELATION_HEADER)) headers.set(CORRELATION_HEADER, crypto.randomUUID());
  const token = getSession().accessToken;
  if (options.auth !== false && token) headers.set('Authorization', `Bearer ${token}`);
  let body: BodyInit | null = null;
  if (options.body !== undefined) {
    headers.set('Content-Type', 'application/json');
    body = JSON.stringify(options.body);
  }
  return fetch(`${config.apiBaseUrl}${path}`, {
    ...options,
    headers,
    body,
    credentials: path.startsWith('/api/v1/auth/') ? 'include' : 'same-origin',
  });
}

async function parse<T>(response: Response): Promise<T> {
  const correlationId = response.headers.get(CORRELATION_HEADER) ?? undefined;
  if (!response.ok) {
    const contentType = response.headers.get('Content-Type') ?? '';
    const problem = contentType.includes('json') ? ((await response.json()) as ProblemDetails) : undefined;
    throw new ApiError(response.status, problem, correlationId);
  }
  if (response.status === 204) return undefined as T;
  return (await response.json()) as T;
}

/** Variant returning the HTTP status and ETag too (202 vs 201, optimistic concurrency). */
export async function requestWithMeta<T>(path: string, options: RequestOptions = {}): Promise<{ data: T; status: number; etag: string | null }> {
  let response = await send(path, options);
  if (response.status === 401 && options.auth !== false && getSession().accessToken && (await refreshSession())) {
    response = await send(path, options);
  } else if (options.auth !== false && (await needsReauthentication(response)) && (await requestReauth())) {
    response = await send(path, options);
  }
  const etag = response.headers.get('ETag');
  const status = response.status;
  return { data: await parse<T>(response), status, etag };
}
