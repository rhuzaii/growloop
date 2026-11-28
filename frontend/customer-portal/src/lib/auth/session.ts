import { useSyncExternalStore } from 'react';
import { config } from '../config';
import type { Membership, TokenResponse } from '../api/types';

/**
 * Customer session (ADR-005): the access token lives in memory only; the refresh token is an HttpOnly cookie the
 * browser sends to /api/v1/auth; the session-bound CSRF token is kept in localStorage. Refresh is single-flight
 * per tab and serialized across tabs with the Web Locks API when available.
 */
export interface SessionState {
  status: 'unknown' | 'anonymous' | 'authenticated';
  accessToken: string | null;
  activeBusinessId: string | null;
  role: string | null;
  requiresBusinessSelection: boolean;
  memberships: Membership[];
}

const CSRF_KEY = 'gl_csrf_cust';
const ANONYMOUS: SessionState = {
  status: 'anonymous', accessToken: null, activeBusinessId: null, role: null, requiresBusinessSelection: false, memberships: [],
};

let state: SessionState = { ...ANONYMOUS, status: 'unknown' };
const listeners = new Set<() => void>();
let inFlight: Promise<boolean> | null = null;

function emit(next: SessionState) {
  state = next;
  listeners.forEach((l) => l());
}

export function getSession(): SessionState {
  return state;
}

export function subscribe(listener: () => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

export function useSession(): SessionState {
  return useSyncExternalStore(subscribe, getSession, getSession);
}

export function applyTokenResponse(token: TokenResponse): void {
  localStorage.setItem(CSRF_KEY, token.csrfToken);
  emit({
    status: 'authenticated',
    accessToken: token.accessToken,
    activeBusinessId: token.activeBusinessId ?? null,
    role: token.role ?? null,
    requiresBusinessSelection: token.requiresBusinessSelection,
    memberships: token.memberships ?? [],
  });
}

export function clearSession(): void {
  localStorage.removeItem(CSRF_KEY);
  emit(ANONYMOUS);
}

async function doRefresh(): Promise<boolean> {
  const csrf = localStorage.getItem(CSRF_KEY);
  if (!csrf) {
    clearSession();
    return false;
  }
  const response = await fetch(`${config.apiBaseUrl}/api/v1/auth/customer/refresh`, {
    method: 'POST',
    credentials: 'include',
    headers: { 'X-CSRF-Token': csrf, 'X-Correlation-Id': crypto.randomUUID(), 'X-GrowLoop-App': 'customer-portal' },
  }).catch(() => null);
  if (!response?.ok) {
    clearSession();
    return false;
  }
  applyTokenResponse((await response.json()) as TokenResponse);
  return true;
}

/** Single-flight refresh; returns whether a valid session exists afterwards. */
export function refreshSession(): Promise<boolean> {
  if (!inFlight) {
    const locks = typeof navigator !== 'undefined' ? navigator.locks : undefined;
    const run: Promise<boolean> = locks ? locks.request('growloop-customer-refresh', () => doRefresh()).then((result) => result) : doRefresh();
    inFlight = run.finally(() => {
      inFlight = null;
    });
  }
  return inFlight;
}

/** Restores the session on page load (no-op when there is nothing to restore). */
export async function initSession(): Promise<void> {
  if (state.status !== 'unknown') return;
  if (!localStorage.getItem(CSRF_KEY)) {
    emit(ANONYMOUS);
    return;
  }
  await refreshSession();
}

export async function logout(): Promise<void> {
  const csrf = localStorage.getItem(CSRF_KEY) ?? '';
  await fetch(`${config.apiBaseUrl}/api/v1/auth/customer/logout`, {
    method: 'POST',
    credentials: 'include',
    headers: { 'X-CSRF-Token': csrf, 'X-GrowLoop-App': 'customer-portal' },
  }).catch(() => undefined);
  clearSession();
}
