/**
 * Re-authentication (ADR-012). Some actions need a recent sign-in; the API then answers `403 REAUTHENTICATION_REQUIRED`.
 * The API client calls {@link requestReauth} for that answer, shows the OTP step registered here, and retries the original
 * request once. Several requests failing at the same time share one prompt.
 */
export type ReauthPrompt = () => Promise<boolean>;

let prompt: ReauthPrompt | null = null;
let pending: Promise<boolean> | null = null;

/** Registered by the component that can show the prompt; pass null to unregister. */
export function setReauthPrompt(next: ReauthPrompt | null): void {
  prompt = next;
  pending = null; // a prompt that was replaced or removed can no longer be answered
}

/** Resolves true once the customer signed in again, false when the prompt was dismissed or none is registered. */
export function requestReauth(): Promise<boolean> {
  if (!prompt) return Promise.resolve(false);
  if (pending) return pending;
  const run: Promise<boolean> = prompt().finally(() => {
    if (pending === run) pending = null;
  });
  pending = run;
  return run;
}
