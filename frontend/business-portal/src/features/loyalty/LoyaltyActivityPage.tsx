import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Alert, Card, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import type { EntryType } from '../../lib/api/types';
import { endOfDayIst, startOfDayIst } from '../../lib/format';
import { Pager } from '../purchases/shared';
import { ActivityList } from './ActivityList';

/** Business-wide loyalty activity (OWNER, MANAGER), newest first. */
export function LoyaltyActivityPage() {
  const [entryType, setEntryType] = useState<EntryType | ''>('');
  const [fromDate, setFromDate] = useState('');
  const [toDate, setToDate] = useState('');
  const [page, setPage] = useState(0);
  const params = { entryType: entryType || undefined, from: fromDate ? startOfDayIst(fromDate) : undefined, to: toDate ? endOfDayIst(toDate) : undefined, page, size: 20 };
  const ledger = useQuery({ queryKey: ['loyalty-ledger', params], queryFn: () => api.loyaltyLedger(params) });
  return (
    <Card title="Loyalty activity">
      <div className="grid gap-x-4 sm:grid-cols-3">
        <div className="mb-4">
          <label htmlFor="entryType" className="mb-1 block text-sm font-medium">Type</label>
          <select id="entryType" value={entryType} onChange={(e) => { setEntryType(e.target.value as EntryType | ''); setPage(0); }}
            className="w-full rounded-md border border-gray-300 px-3 py-2 text-sm">
            <option value="">All</option>
            <option value="EARN">Earned</option>
            <option value="REVERSAL">Reversed</option>
            <option value="ADJUSTMENT">Adjusted</option>
          </select>
        </div>
        <div className="mb-4">
          <label htmlFor="from" className="mb-1 block text-sm font-medium">From date</label>
          <input id="from" type="date" value={fromDate} onChange={(e) => { setFromDate(e.target.value); setPage(0); }} className="w-full rounded-md border border-gray-300 px-3 py-2 text-sm" />
        </div>
        <div className="mb-4">
          <label htmlFor="to" className="mb-1 block text-sm font-medium">To date</label>
          <input id="to" type="date" value={toDate} onChange={(e) => { setToDate(e.target.value); setPage(0); }} className="w-full rounded-md border border-gray-300 px-3 py-2 text-sm" />
        </div>
      </div>
      {ledger.isPending && <Spinner label="Loading activity…" />}
      {ledger.isError && <Alert>{errorMessage(ledger.error)}</Alert>}
      {ledger.data && ledger.data.items.length === 0 && <p className="py-6 text-center text-sm text-muted">No loyalty activity matches these filters.</p>}
      {ledger.data && ledger.data.items.length > 0 && (
        <>
          <ActivityList entries={ledger.data.items} />
          <Pager page={ledger.data.page} totalPages={ledger.data.totalPages} totalElements={ledger.data.totalElements} onPage={setPage} />
        </>
      )}
    </Card>
  );
}
