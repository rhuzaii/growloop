import type { LoyaltyProgramDetail, ProgramRequest } from '../../lib/api/types';
import { paiseToAmount, toPaise } from '../../lib/format';

type LoyaltyType = 'STAMPS' | 'POINTS';

export interface FormState {
  name: string; description: string; type: LoyaltyType; minimum: string; amountStep: string; pointsPerStep: string;
  rewardThreshold: string; terms: string; startsAt: string; endsAt: string;
}

export const EMPTY: FormState = { name: '', description: '', type: 'STAMPS', minimum: '0', amountStep: '100', pointsPerStep: '10', rewardThreshold: '5',
  terms: '', startsAt: '', endsAt: '' };

export function fromProgram(p: LoyaltyProgramDetail): FormState {
  const v = p.currentVersion;
  const r = v.earningRule;
  return { name: v.name, description: v.description ?? '', type: p.type, minimum: r.minimumPurchaseAmount,
    amountStep: r.kind === 'POINTS_PER_AMOUNT_SPENT' ? r.amountStep : '100', pointsPerStep: r.kind === 'POINTS_PER_AMOUNT_SPENT' ? String(r.pointsPerStep) : '10',
    rewardThreshold: String(v.rewardThreshold), terms: v.termsAndConditions ?? '', startsAt: v.startsAt?.slice(0, 10) ?? '', endsAt: v.endsAt?.slice(0, 10) ?? '' };
}

/** "100" → "100.00" (contract money has exactly two decimals); null when invalid. */
function money(text: string): string | null {
  const paise = toPaise(text.trim());
  return paise === null ? null : paiseToAmount(paise);
}

/** Client-side checks for quick feedback; the server validates everything again (400/422). */
export function buildRequest(f: FormState): { request?: ProgramRequest; errors: Partial<Record<keyof FormState, string>> } {
  const errors: Partial<Record<keyof FormState, string>> = {};
  if (!f.name.trim()) errors.name = 'Enter a program name.';
  const minimum = money(f.minimum);
  if (minimum === null) errors.minimum = 'Enter an amount, for example 100 or 99.50.';
  const threshold = Number(f.rewardThreshold);
  if (!Number.isInteger(threshold) || threshold < 1 || threshold > 100000) errors.rewardThreshold = 'Enter a whole number from 1 to 100,000.';
  let step: string | null = null;
  let perStep = 0;
  if (f.type === 'POINTS') {
    step = money(f.amountStep);
    if (step === null || Number(step) <= 0) errors.amountStep = 'Enter an amount greater than 0.';
    perStep = Number(f.pointsPerStep);
    if (!Number.isInteger(perStep) || perStep < 1 || perStep > 10000) errors.pointsPerStep = 'Enter a whole number from 1 to 10,000.';
  }
  if (f.startsAt && f.endsAt && f.endsAt <= f.startsAt) errors.endsAt = 'The end date must be after the start date.';
  if (Object.keys(errors).length) return { errors };
  const earningRule = f.type === 'STAMPS'
    ? { kind: 'ONE_STAMP_PER_ELIGIBLE_PURCHASE' as const, minimumPurchaseAmount: minimum as string, currency: 'INR' as const }
    : { kind: 'POINTS_PER_AMOUNT_SPENT' as const, amountStep: step as string, pointsPerStep: perStep, minimumPurchaseAmount: minimum as string, currency: 'INR' as const };
  return {
    errors,
    request: {
      name: f.name.trim(), description: f.description.trim() || null, type: f.type, earningRule, rewardThreshold: threshold,
      termsAndConditions: f.terms.trim() || null,
      startsAt: f.startsAt ? new Date(`${f.startsAt}T00:00:00+05:30`).toISOString() : null,
      endsAt: f.endsAt ? new Date(`${f.endsAt}T00:00:00+05:30`).toISOString() : null,
    },
  };
}
