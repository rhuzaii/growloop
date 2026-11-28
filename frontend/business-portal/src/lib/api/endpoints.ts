import { request, requestWithMeta } from './http';
import type {
  ActivationCode, BusinessCustomer, BusinessCustomerPage, BusinessProfile, CancelPurchaseRequest, CreatePurchaseRequest, JoinLink,
  OwnerRegistrationResponse, Purchase, PurchasePage, PurchaseStatus, RegistrationStatus, StaffMember, StaffPage, TokenResponse,
  UpdateBusinessRequest,
} from './types';

/** Filters of GET /api/v1/purchases (the business always comes from the token, never from here). */
export interface PurchaseFilters {
  customerId?: string | undefined;
  status?: PurchaseStatus | undefined;
  from?: string | undefined;
  to?: string | undefined;
  page?: number;
  size?: number;
  sort?: 'purchasedAt,desc' | 'purchasedAt,asc' | 'amount,desc' | 'amount,asc';
}

function query(params: Record<string, string | number | undefined>): string {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== '') search.set(key, String(value));
  }
  const text = search.toString();
  return text ? `?${text}` : '';
}

/** One function per contract operation used by this portal (contracts/identity, contracts/business). */
export const api = {
  startOwnerRegistration: (body: { ownerName: string; email: string; password: string }) =>
    request<OwnerRegistrationResponse>('/api/v1/auth/owner-registrations', { method: 'POST', body, auth: false }),
  registerBusiness: (idempotencyKey: string, body: { registrationTicket: string; businessName: string; phone?: string | null }) =>
    requestWithMeta<RegistrationStatus>('/api/v1/businesses/register', {
      method: 'POST', body, auth: false, headers: { 'Idempotency-Key': idempotencyKey },
    }),
  registrationStatus: (registrationId: string) =>
    request<RegistrationStatus>(`/api/v1/businesses/registrations/${registrationId}`, { auth: false }),
  login: (body: { email: string; password: string }) =>
    request<TokenResponse>('/api/v1/auth/login', { method: 'POST', body, auth: false }),
  selectBusiness: (businessId: string) =>
    request<TokenResponse>('/api/v1/auth/session/active-business', { method: 'POST', body: { businessId } }),
  activateStaff: (body: { email: string; activationCode: string; password: string }) =>
    request<undefined>('/api/v1/auth/staff-activations', { method: 'POST', body, auth: false }),
  myBusiness: () => requestWithMeta<BusinessProfile>('/api/v1/businesses/me'),
  updateBusiness: (etag: string, body: UpdateBusinessRequest) =>
    requestWithMeta<BusinessProfile>('/api/v1/businesses/me', { method: 'PUT', body, headers: { 'If-Match': etag } }),
  changeJoinSlug: (etag: string, joinSlug: string) =>
    requestWithMeta<BusinessProfile>('/api/v1/businesses/me/join-slug', { method: 'PATCH', body: { joinSlug }, headers: { 'If-Match': etag } }),
  changeStatus: (etag: string, status: 'ACTIVE' | 'INACTIVE') =>
    requestWithMeta<BusinessProfile>('/api/v1/businesses/me/status', { method: 'PATCH', body: { status }, headers: { 'If-Match': etag } }),
  joinLink: () => request<JoinLink>('/api/v1/businesses/me/qr'),
  staff: () => request<StaffPage>('/api/v1/staff?size=100'),
  addStaff: (idempotencyKey: string, body: { email: string; displayName: string; role: 'MANAGER' | 'STAFF' }) =>
    request<StaffMember>('/api/v1/staff', { method: 'POST', body, headers: { 'Idempotency-Key': idempotencyKey } }),
  activationCode: (staffId: string) => request<ActivationCode>(`/api/v1/staff/${staffId}/activation-code`, { method: 'POST' }),
  changeRole: (staffId: string, version: number, role: 'MANAGER' | 'STAFF') =>
    request<StaffMember>(`/api/v1/staff/${staffId}/role`, { method: 'PATCH', body: { role }, headers: { 'If-Match': `"${version}"` } }),
  suspend: (staffId: string) => request<StaffMember>(`/api/v1/staff/${staffId}/suspend`, { method: 'POST' }),
  reactivate: (staffId: string) => request<StaffMember>(`/api/v1/staff/${staffId}/reactivate`, { method: 'POST' }),

  // Phase 3 — customers (contracts/customer, business-customers) and purchases (contracts/purchase).
  searchCustomers: (params: { q?: string; page?: number; size?: number; sort?: string }) =>
    request<BusinessCustomerPage>(`/api/v1/customers${query(params)}`),
  customersByIds: (ids: string[]) => request<BusinessCustomerPage>(`/api/v1/customers${query({ ids: ids.join(','), size: 100 })}`),
  customer: (customerId: string) => request<BusinessCustomer>(`/api/v1/customers/${encodeURIComponent(customerId)}`),
  purchases: (filters: PurchaseFilters) => request<PurchasePage>(`/api/v1/purchases${query({ ...filters })}`),
  purchase: (purchaseId: string) => request<Purchase>(`/api/v1/purchases/${encodeURIComponent(purchaseId)}`),
  createPurchase: (idempotencyKey: string, body: CreatePurchaseRequest) =>
    request<Purchase>('/api/v1/purchases', { method: 'POST', body, headers: { 'Idempotency-Key': idempotencyKey } }),
  cancelPurchase: (purchaseId: string, idempotencyKey: string, body: CancelPurchaseRequest) =>
    request<Purchase>(`/api/v1/purchases/${encodeURIComponent(purchaseId)}/cancel`, {
      method: 'POST', body, headers: { 'Idempotency-Key': idempotencyKey },
    }),
};
