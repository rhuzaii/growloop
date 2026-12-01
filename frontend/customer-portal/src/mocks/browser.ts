import { setupWorker } from 'msw/browser';
import { expireMockAuthentication, handlers } from './handlers';

export const worker = setupWorker(...handlers);

/** Dev console helper: `__growloopMock.expireAuthentication()` makes the next account deletion ask for a new code. */
(window as unknown as { __growloopMock: Record<string, () => void> }).__growloopMock = { expireAuthentication: expireMockAuthentication };
