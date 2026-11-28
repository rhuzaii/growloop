/** ADR-006: a just-registered customer may briefly be unknown to Purchase; retry the SAME request (same key). */
export const linkRetry = { attempts: 5, delayMs: 2000 };
