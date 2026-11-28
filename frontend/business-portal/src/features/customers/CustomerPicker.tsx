import { useQuery } from '@tanstack/react-query';
import { useEffect, useId, useState } from 'react';
import { Alert } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import type { BusinessCustomer } from '../../lib/api/types';
import { customerPhone, MIN_SEARCH } from './customerFormat';

/**
 * Finds a customer of the active café by name, phone or customer ID (ADR-011 §3: at least 3 characters).
 * Results come from Customer Service and are already limited to this café; STAFF see masked numbers.
 */
export function CustomerPicker({ label = 'Find customer', onSelect }: { label?: string; onSelect: (customer: BusinessCustomer) => void }) {
  const id = useId();
  const [text, setText] = useState('');
  const [term, setTerm] = useState('');

  useEffect(() => {
    const timer = setTimeout(() => setTerm(text.trim()), 250);
    return () => clearTimeout(timer);
  }, [text]);

  const results = useQuery({
    queryKey: ['customer-search', term],
    queryFn: () => api.searchCustomers({ q: term, size: 10 }),
    enabled: term.length >= MIN_SEARCH,
  });

  return (
    <div className="mb-4">
      <label htmlFor={id} className="mb-1 block text-sm font-medium">{label}</label>
      <input id={id} type="search" value={text} onChange={(e) => setText(e.target.value)} autoComplete="off"
        placeholder="Name, phone number or customer ID" aria-describedby={`${id}-help`}
        className="w-full rounded-md border border-gray-300 px-3 py-2 text-sm" />
      <p id={`${id}-help`} className="mt-1 text-xs text-muted">Type at least {MIN_SEARCH} characters.</p>
      {term.length >= MIN_SEARCH && results.isPending && <p role="status" className="mt-2 text-sm text-muted">Searching…</p>}
      {results.isError && <div className="mt-2"><Alert>{errorMessage(results.error)}</Alert></div>}
      {results.data && results.data.items.length === 0 && (
        <p className="mt-2 text-sm text-muted">No customers of this café match “{term}”.</p>
      )}
      {results.data && results.data.items.length > 0 && (
        <ul className="mt-2 divide-y divide-gray-100 rounded-md border border-gray-200" aria-label="Matching customers">
          {results.data.items.map((c) => (
            <li key={c.customerId}>
              <button type="button" onClick={() => onSelect(c)} className="flex w-full items-center justify-between px-3 py-2 text-left text-sm hover:bg-gray-50">
                <span className="font-medium">{c.fullName}</span>
                <span className="font-mono text-xs text-muted">{customerPhone(c)}</span>
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
