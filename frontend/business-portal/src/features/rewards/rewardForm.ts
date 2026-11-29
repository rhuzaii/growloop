import type { Reward, RewardRequest, RewardType } from '../../lib/api/types';
import { endOfDayIst, paiseToAmount, startOfDayIst, toPaise } from '../../lib/format';

export interface RewardFormState {
  name: string; description: string; category: string; rewardType: RewardType; discountPercent: string; discountAmount: string;
  requiredBalance: string; perCustomerLimit: string; totalLimit: string; validFrom: string; expiresAt: string; redemptionInstructions: string;
}

export const EMPTY_REWARD: RewardFormState = {
  name: '', description: '', category: '', rewardType: 'FREE_ITEM', discountPercent: '', discountAmount: '', requiredBalance: '5',
  perCustomerLimit: '', totalLimit: '', validFrom: '', expiresAt: '', redemptionInstructions: 'Show this code at the counter before you pay.',
};

/** The calendar day (yyyy-mm-dd) in India of an instant; for an exclusive end, the last day it covers. */
function istDate(iso: string, exclusiveEnd: boolean): string {
  const t = new Date(iso).getTime() - (exclusiveEnd ? 1 : 0);
  return new Date(t + 5.5 * 60 * 60 * 1000).toISOString().slice(0, 10);
}

export function fromReward(r: Reward): RewardFormState {
  return {
    name: r.name, description: r.description ?? '', category: r.category ?? '', rewardType: r.rewardType,
    discountPercent: r.discountPercent === null ? '' : String(r.discountPercent), discountAmount: r.discountAmount ?? '',
    requiredBalance: String(r.requiredBalance), perCustomerLimit: r.perCustomerLimit === null ? '' : String(r.perCustomerLimit),
    totalLimit: r.totalLimit === null ? '' : String(r.totalLimit), validFrom: r.validFrom ? istDate(r.validFrom, false) : '', expiresAt: r.expiresAt ? istDate(r.expiresAt, true) : '',
    redemptionInstructions: r.redemptionInstructions ?? '',
  };
}

type Errors = Partial<Record<keyof RewardFormState, string>>;

function wholeNumber(text: string, min: number, max: number): number | null {
  const n = Number(text.trim());
  return text.trim() !== '' && Number.isInteger(n) && n >= min && n <= max ? n : null;
}

/** Client-side checks for quick feedback; the server validates everything again and decides eligibility. */
export function buildRewardRequest(f: RewardFormState, loyaltyType: 'STAMPS' | 'POINTS'): { request?: RewardRequest; errors: Errors } {
  const errors: Errors = {};
  if (f.name.trim().length < 2) errors.name = 'Enter a reward name (at least 2 characters).';
  const required = wholeNumber(f.requiredBalance, 1, 100000);
  if (required === null) errors.requiredBalance = 'Enter a whole number from 1 to 100,000.';
  let percent: number | null = null;
  let amount: string | null = null;
  if (f.rewardType === 'PERCENT_DISCOUNT') {
    percent = wholeNumber(f.discountPercent, 1, 100);
    if (percent === null) errors.discountPercent = 'Enter a percentage from 1 to 100.';
  }
  if (f.rewardType === 'FIXED_DISCOUNT') {
    const paise = toPaise(f.discountAmount.trim());
    if (paise === null || paise <= 0 || paise > 10_000_000) errors.discountAmount = 'Enter an amount greater than 0, for example 50 or 49.50.';
    else amount = paiseToAmount(paise);
  }
  const perCustomer = f.perCustomerLimit.trim() === '' ? null : wholeNumber(f.perCustomerLimit, 1, 1000);
  if (f.perCustomerLimit.trim() !== '' && perCustomer === null) errors.perCustomerLimit = 'Leave empty for no limit, or enter 1 to 1,000.';
  const total = f.totalLimit.trim() === '' ? null : wholeNumber(f.totalLimit, 1, 1_000_000);
  if (f.totalLimit.trim() !== '' && total === null) errors.totalLimit = 'Leave empty for no limit, or enter 1 to 1,000,000.';
  if (perCustomer !== null && total !== null && total < perCustomer) errors.totalLimit = 'The total limit cannot be lower than the per-customer limit.';
  const validFrom = f.validFrom ? startOfDayIst(f.validFrom) : null;
  const expiresAt = f.expiresAt ? endOfDayIst(f.expiresAt) : null;
  if (validFrom && expiresAt && validFrom >= expiresAt) errors.expiresAt = 'The last day must be on or after the first day.';
  if (f.description.length > 500) errors.description = 'Use at most 500 characters.';
  if (f.redemptionInstructions.length > 500) errors.redemptionInstructions = 'Use at most 500 characters.';
  if (f.category.length > 40) errors.category = 'Use at most 40 characters.';
  if (Object.keys(errors).length > 0 || required === null) return { errors };
  return {
    errors,
    request: {
      name: f.name.trim(), description: f.description.trim() || null, category: f.category.trim() || null, rewardType: f.rewardType,
      discountPercent: percent, discountAmount: amount, loyaltyType, requiredBalance: required, perCustomerLimit: perCustomer, totalLimit: total,
      validFrom, expiresAt, redemptionInstructions: f.redemptionInstructions.trim() || null,
    },
  };
}
