import type { RedemptionStatus, RewardSummary, UnlockStatus } from '../../lib/api/types';
import { formatMoney } from '../../lib/format';
import { unit } from '../home/loyaltyLabels';

/** "Free item", "10% off", "₹50.00 off" — what the café gives; never a price calculation. */
export function valueLabel(r: { rewardType: RewardSummary['rewardType']; discountPercent?: number | null; discountAmount?: string | null }): string {
  switch (r.rewardType) {
    case 'PERCENT_DISCOUNT': return `${r.discountPercent ?? 0}% off`;
    case 'FIXED_DISCOUNT': return `${formatMoney(r.discountAmount ?? '0')} off`;
    case 'FREE_ADD_ON': return 'Free add-on';
    default: return 'Free item';
  }
}

export function cost(loyaltyType: string, n: number): string {
  return unit(loyaltyType, n);
}

export const HINT: Record<string, string> = {
  ELIGIBLE: 'You can redeem this now',
  NEEDS_MORE_BALANCE: 'Keep collecting',
  REDEMPTION_OPEN: 'You have a code for this',
  LIMIT_REACHED: 'Redemption limit reached',
};

export const UNLOCK: Record<UnlockStatus, string> = {
  AVAILABLE: 'Unlocked', IN_REDEMPTION: 'Code issued', REDEEMED: 'Redeemed', LAPSED: 'No longer enough balance', EXPIRED: 'Expired',
};

export const REDEMPTION: Record<RedemptionStatus, string> = {
  RESERVING: 'Getting your code ready', ISSUED: 'Ready to show at the counter', REDEEMING: 'Being confirmed by the café', REDEEMED: 'Redeemed',
  RELEASING: 'Closing', EXPIRED: 'Code expired', CANCELLED: 'Cancelled', FAILED: 'Could not be reserved', NEEDS_REVIEW: 'Being checked by the café',
};

export function countdown(seconds: number): string {
  const m = Math.floor(seconds / 60);
  const s = seconds % 60;
  return `${m}:${String(s).padStart(2, '0')}`;
}
