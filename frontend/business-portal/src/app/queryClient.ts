import { QueryClient } from '@tanstack/react-query';
import { isApiError } from '../lib/api/problem';

const MAX_RETRIES = 3;

/** Retries only failures the server marks as retryable (or network errors), never 4xx business errors. */
export function shouldRetry(failureCount: number, error: unknown): boolean {
  if (failureCount >= MAX_RETRIES) return false;
  if (isApiError(error)) return error.retryable || error.status >= 500;
  return true;
}

export function createQueryClient(): QueryClient {
  return new QueryClient({
    defaultOptions: {
      queries: { retry: shouldRetry, staleTime: 30_000, refetchOnWindowFocus: false },
      mutations: { retry: false },
    },
  });
}
