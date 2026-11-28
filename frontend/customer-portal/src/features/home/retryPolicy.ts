/** ADR-006: right after joining, Purchase may not know the membership yet. That is a loading state, retried. */
export const pendingRetry = { attempts: 5, delayMs: 2000 };
