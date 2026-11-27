import { describe, expect, it } from 'vitest';
import { ApiError } from '../lib/api/problem';
import { shouldRetry } from './queryClient';

const problem = (status: number, retryable: boolean) =>
  new ApiError(status, { type: 'about:blank', title: 't', status, code: 'X', correlationId: 'c', retryable }, undefined);

describe('shouldRetry', () => {
  it('retries retryable problems and server errors', () => {
    expect(shouldRetry(0, problem(409, true))).toBe(true);
    expect(shouldRetry(0, problem(503, false))).toBe(true);
  });
  it('never retries business errors or beyond the limit', () => {
    expect(shouldRetry(0, problem(422, false))).toBe(false);
    expect(shouldRetry(3, problem(409, true))).toBe(false);
  });
});
