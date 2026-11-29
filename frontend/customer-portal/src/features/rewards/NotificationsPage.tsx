import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Link } from 'react-router';
import { Alert, Button, Card, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import type { RewardNotification } from '../../lib/api/types';
import { formatDateTime } from '../../lib/format';

const TEXT: Record<RewardNotification['type'], (name: string) => string> = {
  REWARD_UNLOCKED: (name) => `You unlocked ${name}!`,
  REWARD_REDEEMED: (name) => `${name} was redeemed.`,
  REDEMPTION_EXPIRED: (name) => `Your code for ${name} expired. Your balance was returned.`,
};

/** In-app reward notifications (ADR-013): transactional messages, independent of marketing consent. */
export function NotificationsPage() {
  const queryClient = useQueryClient();
  const list = useQuery({ queryKey: ['notifications'], queryFn: () => api.notifications() });
  const refresh = () => void queryClient.invalidateQueries({ queryKey: ['notifications'] });
  const readAll = useMutation({ mutationFn: api.readAllNotifications, onSuccess: refresh });
  const read = useMutation({ mutationFn: (id: string) => api.readNotification(id), onSuccess: refresh });

  return (
    <Card title="Notifications" actions={list.data && list.data.unreadCount > 0
      ? <Button variant="secondary" disabled={readAll.isPending} onClick={() => readAll.mutate()}>Mark all read</Button> : undefined}>
      {list.isPending && <Spinner />}
      {list.isError && <Alert>{errorMessage(list.error)}</Alert>}
      {list.data && list.data.items.length === 0 && <p className="text-sm text-muted">No notifications yet.</p>}
      {list.data && list.data.items.length > 0 && (
        <ul className="divide-y divide-gray-100" aria-label="Notifications">
          {list.data.items.map((n) => (
            <li key={n.notificationId} className="flex items-start justify-between gap-3 py-3">
              <div>
                <p className={`text-sm ${n.readAt ? '' : 'font-semibold'}`}>{TEXT[n.type](n.rewardName)}</p>
                <p className="text-xs text-muted">{formatDateTime(n.createdAt)}</p>
                <Link className="text-xs text-brand-700 underline" onClick={() => { if (!n.readAt) read.mutate(n.notificationId); }}
                  to={n.redemptionId ? `/home/redemptions/${n.redemptionId}` : `/home/rewards/${n.rewardId}`}>View</Link>
              </div>
              {!n.readAt && <span className="mt-1 h-2 w-2 shrink-0 rounded-full bg-brand-600" aria-label="Unread" />}
            </li>
          ))}
        </ul>
      )}
    </Card>
  );
}
