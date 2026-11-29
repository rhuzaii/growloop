import type { BadgeIcon, Goal, Metric, MissionStatus } from '../../lib/api/types';

export const METRIC_LABEL: Record<Metric, string> = {
  VISIT_COUNT: 'Visits', PURCHASE_COUNT: 'Purchases', CONSECUTIVE_VISIT_DAYS: 'Days in a row', LOYALTY_EARNED: 'Stamps or points earned',
};

export const MISSION_TYPES: { value: Metric | 'COMBINATION'; label: string }[] = [
  { value: 'VISIT_COUNT', label: 'Visit a number of times' },
  { value: 'PURCHASE_COUNT', label: 'Make a number of purchases' },
  { value: 'CONSECUTIVE_VISIT_DAYS', label: 'Visit on consecutive days' },
  { value: 'LOYALTY_EARNED', label: 'Earn stamps or points' },
  { value: 'COMBINATION', label: 'Combination of goals' },
];

/** "Visit 3 times", "Make 2 purchases within 7 days", … */
export function goalText(g: Pick<Goal, 'metric' | 'target'> & { withinDays?: number | null }): string {
  switch (g.metric) {
    case 'VISIT_COUNT': return `Visit ${g.target} time${g.target === 1 ? '' : 's'}`;
    case 'PURCHASE_COUNT': return `Make ${g.target} purchase${g.target === 1 ? '' : 's'}${g.withinDays ? ` within ${g.withinDays} days` : ''}`;
    case 'CONSECUTIVE_VISIT_DAYS': return `Visit ${g.target} days in a row`;
    default: return `Earn ${g.target} stamps or points`;
  }
}

export const STATUS_BADGE: Record<MissionStatus, string> = {
  DRAFT: 'bg-amber-50 text-amber-800', ACTIVE: 'bg-green-50 text-green-800', PAUSED: 'bg-blue-50 text-blue-800',
  ENDED: 'bg-gray-100 text-gray-700', ARCHIVED: 'bg-gray-100 text-gray-500',
};

export const ICONS: Record<BadgeIcon, string> = {
  CUP: '☕', STAR: '⭐', FLAME: '🔥', COMPASS: '🧭', CROWN: '👑', HEART: '❤️', MEDAL: '🏅', LEAF: '🍃',
};

export const BADGE_METRICS: { value: string; label: string }[] = [
  { value: 'VISIT_COUNT', label: 'Visits' }, { value: 'PURCHASE_COUNT', label: 'Purchases' }, { value: 'LONGEST_STREAK', label: 'Longest visit streak (days)' },
  { value: 'MISSIONS_COMPLETED', label: 'Missions completed' }, { value: 'LOYALTY_EARNED', label: 'Stamps or points earned' },
];

export function badgeConditionText(metric: string, threshold: number): string {
  const label = BADGE_METRICS.find((m) => m.value === metric)?.label ?? metric;
  return `${label}: ${threshold}`;
}
