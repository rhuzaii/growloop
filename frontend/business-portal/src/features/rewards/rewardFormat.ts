import type { RedemptionStatus, RewardStatus, RewardSummary, RewardType } from '../../lib/api/types';
import { formatMoney } from '../../lib/format';
import { unit } from '../loyalty/loyaltyFormat';

export const REWARD_TYPES: { value: RewardType; label: string }[] = [
  { value: 'FREE_ITEM', label: 'Free item (e.g. a coffee or a dessert)' },
  { value: 'FREE_ADD_ON', label: 'Free add-on (e.g. an extra shot)' },
  { value: 'PERCENT_DISCOUNT', label: 'Percentage discount' },
  { value: 'FIXED_DISCOUNT', label: 'Fixed discount in ₹' },
];

/** What staff give at the counter: "Free item", "10% off", "₹50.00 off". GrowLoop never applies a discount itself. */
export function valueLabel(r: { rewardType: RewardSummary['rewardType']; discountPercent?: number | null; discountAmount?: string | null }): string {
  switch (r.rewardType) {
    case 'PERCENT_DISCOUNT': return `${r.discountPercent ?? 0}% off`;
    case 'FIXED_DISCOUNT': return `${formatMoney(r.discountAmount ?? '0')} off`;
    case 'FREE_ADD_ON': return 'Free add-on';
    default: return 'Free item';
  }
}

export function requirementLabel(loyaltyType: string, n: number): string {
  return unit(loyaltyType, n);
}

export const REWARD_BADGE: Record<RewardStatus, string> = {
  ACTIVE: 'bg-green-50 text-green-800', INACTIVE: 'bg-gray-100 text-gray-700', DRAFT: 'bg-amber-50 text-amber-800', ARCHIVED: 'bg-gray-100 text-gray-500',
};

const REDEMPTION: Record<RedemptionStatus, string> = {
  RESERVING: 'Reserving', ISSUED: 'Code issued', REDEEMING: 'Processing', REDEEMED: 'Redeemed', RELEASING: 'Closing', EXPIRED: 'Expired',
  CANCELLED: 'Cancelled', FAILED: 'Failed', NEEDS_REVIEW: 'Needs review',
};

export function redemptionLabel(status: RedemptionStatus): string {
  return REDEMPTION[status];
}

export const REDEMPTION_BADGE: Record<RedemptionStatus, string> = {
  RESERVING: 'bg-amber-50 text-amber-800', ISSUED: 'bg-blue-50 text-blue-800', REDEEMING: 'bg-amber-50 text-amber-800',
  REDEEMED: 'bg-green-50 text-green-800', RELEASING: 'bg-gray-100 text-gray-700', EXPIRED: 'bg-gray-100 text-gray-700',
  CANCELLED: 'bg-gray-100 text-gray-700', FAILED: 'bg-red-50 text-red-800', NEEDS_REVIEW: 'bg-red-50 text-red-800',
};

export const REDEMPTION_STATUSES = Object.keys(REDEMPTION) as RedemptionStatus[];

/** "XXXX-XXXX" as staff type it; the server normalizes again (ADR-009). */
export function formatCodeInput(raw: string): string {
  const clean = raw.toUpperCase().replace(/[^0-9A-Z]/g, '').slice(0, 8);
  return clean.length > 4 ? `${clean.slice(0, 4)}-${clean.slice(4)}` : clean;
}
