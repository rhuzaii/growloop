import type { RequestHandler } from 'msw';

/**
 * Development/test mock handlers. Added per phase from contract examples (contracts/), and only for
 * endpoints whose backend is not yet implemented. Never imported by production code paths.
 */
export const handlers: RequestHandler[] = [];
