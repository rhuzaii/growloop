import type { Achievement, MyMission } from '../../lib/api/types';

type Goal = { metric: string; target: number; withinDays?: number | null };

/** "Visit 3 times", "Make 2 purchases within 7 days", … (display only; the server decides progress). */
export function goalText(g: Goal): string {
  switch (g.metric) {
    case 'VISIT_COUNT': return `Visit ${g.target} time${g.target === 1 ? '' : 's'}`;
    case 'PURCHASE_COUNT': return `Make ${g.target} purchase${g.target === 1 ? '' : 's'}${g.withinDays ? ` within ${g.withinDays} days` : ''}`;
    case 'CONSECUTIVE_VISIT_DAYS': return `Visit ${g.target} days in a row`;
    default: return `Earn ${g.target} stamps or points`;
  }
}

export const METRIC_UNIT: Record<string, string> = {
  VISIT_COUNT: 'visits', PURCHASE_COUNT: 'purchases', CONSECUTIVE_VISIT_DAYS: 'days in a row', LOYALTY_EARNED: 'stamps or points',
  LONGEST_STREAK: 'day streak', MISSIONS_COMPLETED: 'missions completed',
};

export const ICONS: Record<string, string> = {
  CUP: '☕', STAR: '⭐', FLAME: '🔥', COMPASS: '🧭', CROWN: '👑', HEART: '❤️', MEDAL: '🏅', LEAF: '🍃',
};

export function rewardText(outcome: MyMission['outcome']): string | null {
  return outcome.kind === 'LOYALTY_BONUS' && outcome.amount ? `${outcome.amount} bonus stamps or points` : null;
}

export function bonusStatus(m: Pick<MyMission, 'outcomeStatus' | 'outcome'>): string | null {
  if (m.outcome.kind !== 'LOYALTY_BONUS') return null;
  switch (m.outcomeStatus) {
    case 'GRANTED': return 'Bonus added to your card';
    case 'PENDING': return 'Bonus on its way';
    case 'FAILED': return 'The café could not add the bonus; ask at the counter';
    default: return null;
  }
}

export function achievementText(a: Achievement): string {
  switch (a.kind) {
    case 'BADGE_UNLOCKED': return `Badge unlocked: ${a.title}`;
    case 'MISSION_COMPLETED': return `Mission completed: ${a.title}`;
    case 'CHALLENGE_COMPLETED': return `Challenge completed: ${a.title}`;
    default: return `Streak milestone: ${a.title}`;
  }
}
