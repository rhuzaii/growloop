import { useQuery } from '@tanstack/react-query';
import { api } from '../../lib/api/endpoints';
import { currentUserId, useSession } from '../../lib/auth/session';
import { shortId } from '../../lib/format';

/** Customer names for the IDs on a page, in one request (Phase 3 D4). Purchases themselves carry IDs only. */
export function useCustomerNames(ids: string[]): Map<string, string> {
  const unique = [...new Set(ids)].sort();
  const names = useQuery({
    queryKey: ['customer-names', unique],
    queryFn: () => api.customersByIds(unique),
    enabled: unique.length > 0,
    staleTime: 60_000,
  });
  return new Map((names.data?.items ?? []).map((c) => [c.customerId, c.fullName]));
}

/**
 * Who recorded or cancelled a purchase. OWNER/MANAGER can read the staff directory; STAFF cannot (ADR-011 §3),
 * so they see "You" or "Another team member".
 */
export function useStaffNames(): (userId: string | null | undefined) => string {
  const session = useSession();
  const me = currentUserId();
  const canReadDirectory = session.role === 'OWNER' || session.role === 'MANAGER';
  const staff = useQuery({ queryKey: ['staff'], queryFn: api.staff, enabled: canReadDirectory, staleTime: 60_000 });
  const byUser = new Map((staff.data?.items ?? []).filter((s) => s.userId).map((s) => [s.userId as string, s.displayName]));
  return (userId) => {
    if (!userId) return '';
    if (userId === me) return 'You';
    return byUser.get(userId) ?? (canReadDirectory ? `Team member ${shortId(userId)}` : 'Another team member');
  };
}
