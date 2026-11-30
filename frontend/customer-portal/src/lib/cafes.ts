/**
 * Names of cafés the customer joined on this device, for display only (the membership list from Customer Service
 * carries business IDs only). Never used for authorization.
 */
const KEY = 'gl_cafes';

export interface KnownCafe {
  businessId: string;
  name: string;
  joinSlug: string;
}

export function rememberCafe(cafe: KnownCafe): void {
  const all = knownCafes().filter((c) => c.businessId !== cafe.businessId);
  localStorage.setItem(KEY, JSON.stringify([cafe, ...all].slice(0, 20)));
}

export function knownCafes(): KnownCafe[] {
  try {
    const parsed: unknown = JSON.parse(localStorage.getItem(KEY) ?? '[]');
    return Array.isArray(parsed) ? (parsed as KnownCafe[]) : [];
  } catch {
    return [];
  }
}

/** Forgets the cafés remembered on this device (used when the account is deleted). */
export function forgetCafes(): void {
  localStorage.removeItem(KEY);
}
