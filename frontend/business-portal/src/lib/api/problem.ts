import type { components } from './generated/shared';

/** GrowLoop Problem Details (contracts/shared/problem-details.schema.json), generated from the shared OpenAPI. */
export type ProblemDetails = components['schemas']['ProblemDetails'];

/** Error thrown by the API client for any non-2xx response. */
export class ApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly retryable: boolean;
  readonly correlationId: string | undefined;
  readonly problem: ProblemDetails | undefined;

  constructor(status: number, problem: ProblemDetails | undefined, correlationId: string | undefined) {
    super(problem?.detail ?? problem?.title ?? `Request failed with status ${status}`);
    this.name = 'ApiError';
    this.status = status;
    this.code = problem?.code ?? `HTTP_${status}`;
    this.retryable = problem?.retryable ?? false;
    this.correlationId = problem?.correlationId ?? correlationId;
    this.problem = problem;
  }
}

export function isApiError(error: unknown): error is ApiError {
  return error instanceof ApiError;
}
