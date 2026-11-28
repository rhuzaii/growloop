import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { type FormEvent, useRef, useState } from 'react';
import { Link, useSearchParams } from 'react-router';
import { Alert, Button, Card, Field, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage, isApiError } from '../../lib/api/problem';
import type { BusinessCustomer, CreatePurchaseRequest, Purchase } from '../../lib/api/types';
import { formatMoney, isMoney, paiseToAmount, toPaise } from '../../lib/format';
import { CustomerPicker } from '../customers/CustomerPicker';
import { linkRetry } from './retryPolicy';
import { customerPhone } from '../customers/customerFormat';


interface ItemRow { name: string; quantity: string; unitPrice: string }

const emptyItem = (): ItemRow => ({ name: '', quantity: '1', unitPrice: '' });

function wait(ms: number) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

/**
 * Record a purchase: choose a customer of this café, enter the amount and a description and/or items, review, submit.
 * One Idempotency-Key per reviewed purchase: resubmitting or retrying sends the same key, so a double click or a
 * network retry can never create two purchases (ADR-011 §1). The server validates everything again.
 */
export function RecordPurchasePage() {
  const queryClient = useQueryClient();
  const [params] = useSearchParams();
  const preselected = params.get('customerId');
  const preselectedCustomer = useQuery({
    queryKey: ['customer', preselected],
    queryFn: () => api.customer(preselected as string),
    enabled: !!preselected,
  });
  const [picked, setPicked] = useState<BusinessCustomer | null>(null);
  const customer = picked ?? preselectedCustomer.data ?? null;
  const [amount, setAmount] = useState('');
  const [description, setDescription] = useState('');
  const [items, setItems] = useState<ItemRow[]>([]);
  const [review, setReview] = useState<CreatePurchaseRequest | null>(null);
  const [problem, setProblem] = useState<string | null>(null);
  const [waiting, setWaiting] = useState(false);
  const [done, setDone] = useState<Purchase | null>(null);
  const key = useRef<string | null>(null);

  const itemTotal = items.reduce<number | null>((sum, item) => {
    const price = toPaise(item.unitPrice);
    const qty = Number(item.quantity);
    if (sum === null || price === null || !Number.isInteger(qty) || qty < 1) return null;
    return sum + price * qty;
  }, 0);

  const submit = useMutation({
    mutationFn: async (body: CreatePurchaseRequest) => {
      const idempotencyKey = key.current ?? crypto.randomUUID();
      key.current = idempotencyKey;
      for (let attempt = 1; ; attempt++) {
        try {
          return await api.createPurchase(idempotencyKey, body);
        } catch (e) {
          const retryable = isApiError(e) && (e.code === 'CUSTOMER_LINK_PENDING' || e.code === 'IDEMPOTENCY_KEY_IN_PROGRESS');
          if (!retryable || attempt >= linkRetry.attempts) throw e;
          setWaiting(true);
          await wait(linkRetry.delayMs);
        }
      }
    },
    onSuccess: (purchase) => {
      setDone(purchase);
      key.current = null;
      void queryClient.invalidateQueries({ queryKey: ['purchases'] });
    },
    onError: (e) => {
      if (isApiError(e) && e.code === 'CUSTOMER_LINK_PENDING') {
        setProblem('Customer not found in this café. Check that they joined using this café\'s QR code.');
      } else {
        setProblem(errorMessage(e));
      }
      // A final answer was stored for this key; a corrected purchase needs a new key.
      if (!isApiError(e) || !e.retryable) key.current = null;
    },
    onSettled: () => setWaiting(false),
  });

  function toReview(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setProblem(null);
    if (!customer) return setProblem('Choose a customer first.');
    const amountText = amount.trim();
    const amountPaise = toPaise(amountText);
    if (amountPaise === null || amountPaise <= 0) return setProblem('Enter an amount greater than zero, with at most two decimal places.');
    const filled = items.filter((i) => i.name.trim() || i.unitPrice.trim());
    if (!description.trim() && filled.length === 0) return setProblem('Add a short description or at least one item.');
    if (filled.some((i) => !i.name.trim() || toPaise(i.unitPrice.trim()) === null || !/^[1-9][0-9]{0,3}$/.test(i.quantity) || Number(i.quantity) > 1000)) {
      return setProblem('Each item needs a name, a quantity from 1 to 1000 and a price with at most two decimals.');
    }
    if (filled.length > 0) {
      const total = filled.reduce((sum, i) => sum + (toPaise(i.unitPrice.trim()) as number) * Number(i.quantity), 0);
      if (total !== amountPaise) {
        return setProblem(`The items add up to ${formatMoney(paiseToAmount(total))}, but the amount is ${formatMoney(paiseToAmount(amountPaise))}.`);
      }
    }
    key.current = null; // a new purchase to review gets a new key
    setReview({
      customerId: customer.customerId,
      currency: 'INR',
      amount: amountText,
      ...(description.trim() ? { description: description.trim() } : {}),
      ...(filled.length ? { items: filled.map((i) => ({ name: i.name.trim(), quantity: Number(i.quantity), unitPrice: i.unitPrice.trim() })) } : {}),
    });
  }

  function reset() {
    setPicked(null);
    setAmount('');
    setDescription('');
    setItems([]);
    setReview(null);
    setDone(null);
    setProblem(null);
    key.current = null;
  }

  if (done) {
    return (
      <Card title="Purchase recorded">
        <Alert kind="success">
          {formatMoney(done.amount)} recorded for <strong>{customer?.fullName}</strong>.
        </Alert>
        <div className="flex flex-wrap gap-3">
          <Link to={`/app/purchases/${done.purchaseId}`}><Button variant="secondary">View purchase</Button></Link>
          <Button onClick={reset}>Record another purchase</Button>
        </div>
      </Card>
    );
  }

  if (review && customer) {
    return (
      <Card title="Review purchase">
        {problem && <Alert>{problem}</Alert>}
        {waiting && <Alert kind="info">Customer is being set up… retrying.</Alert>}
        <dl className="mb-4 grid grid-cols-1 gap-3 text-sm sm:grid-cols-2">
          <div><dt className="text-muted">Customer</dt><dd className="font-medium">{customer.fullName} · {customerPhone(customer)}</dd></div>
          <div><dt className="text-muted">Amount</dt><dd className="text-xl font-semibold">{formatMoney(review.amount)}</dd></div>
          {review.description && <div className="sm:col-span-2"><dt className="text-muted">Description</dt><dd>{review.description}</dd></div>}
        </dl>
        {review.items && (
          <ul className="mb-4 text-sm" aria-label="Items">
            {review.items.map((i, n) => (
              <li key={n} className="flex justify-between border-b border-gray-100 py-1">
                <span>{i.quantity} × {i.name} @ {formatMoney(i.unitPrice)}</span>
              </li>
            ))}
          </ul>
        )}
        <p className="mb-4 text-xs text-muted">The date and time are set by the server when you confirm.</p>
        <div className="flex flex-wrap gap-3">
          <Button variant="secondary" disabled={submit.isPending} onClick={() => { setReview(null); setProblem(null); }}>Edit</Button>
          <Button disabled={submit.isPending} onClick={() => submit.mutate(review)}>
            {submit.isPending ? 'Recording…' : 'Confirm and record'}
          </Button>
        </div>
      </Card>
    );
  }

  return (
    <Card title="Record purchase">
      {problem && <Alert>{problem}</Alert>}
      {preselected && preselectedCustomer.isPending && <Spinner label="Loading customer…" />}
      {customer ? (
        <p className="mb-4 rounded-md bg-gray-50 px-3 py-2 text-sm">
          Customer: <strong>{customer.fullName}</strong> <span className="font-mono text-xs text-muted">{customerPhone(customer)}</span>{' '}
          <button type="button" className="text-brand-700 underline" onClick={() => setPicked(null)}>Change</button>
        </p>
      ) : (
        <CustomerPicker onSelect={setPicked} />
      )}
      <form onSubmit={toReview} noValidate>
        <Field label="Amount (₹)" name="amount" inputMode="decimal" value={amount} onChange={(e) => setAmount(e.target.value)}
          hint="For example 250 or 180.50" error={amount && !isMoney(amount.trim()) ? 'Use digits with at most two decimal places.' : undefined} />
        <Field label="Description" name="description" maxLength={500} value={description} onChange={(e) => setDescription(e.target.value)}
          hint="Optional if you add items" />
        <fieldset className="mb-4">
          <legend className="mb-2 text-sm font-medium">Items (optional)</legend>
          {items.map((item, n) => (
            <div key={n} className="mb-2 grid grid-cols-[1fr_4rem_6rem_auto] items-end gap-2">
              <input aria-label={`Item ${n + 1} name`} value={item.name} maxLength={120} placeholder="Name"
                onChange={(e) => setItems(items.map((it, k) => (k === n ? { ...it, name: e.target.value } : it)))}
                className="rounded-md border border-gray-300 px-2 py-2 text-sm" />
              <input aria-label={`Item ${n + 1} quantity`} value={item.quantity} inputMode="numeric"
                onChange={(e) => setItems(items.map((it, k) => (k === n ? { ...it, quantity: e.target.value } : it)))}
                className="rounded-md border border-gray-300 px-2 py-2 text-sm" />
              <input aria-label={`Item ${n + 1} unit price`} value={item.unitPrice} inputMode="decimal" placeholder="Price"
                onChange={(e) => setItems(items.map((it, k) => (k === n ? { ...it, unitPrice: e.target.value } : it)))}
                className="rounded-md border border-gray-300 px-2 py-2 text-sm" />
              <button type="button" aria-label={`Remove item ${n + 1}`} className="px-2 py-2 text-sm text-red-700"
                onClick={() => setItems(items.filter((_, k) => k !== n))}>✕</button>
            </div>
          ))}
          <div className="flex items-center justify-between">
            <Button type="button" variant="secondary" onClick={() => setItems([...items, emptyItem()])}>Add item</Button>
            {items.length > 0 && itemTotal !== null && <span className="text-sm text-muted">Items total: {formatMoney(paiseToAmount(itemTotal))}</span>}
          </div>
        </fieldset>
        <Button type="submit">Review</Button>
      </form>
    </Card>
  );
}
