import { request, requestWithMeta } from './http';
import type {
  ActivationCode, BusinessProfile, JoinLink, OwnerRegistrationResponse, RegistrationStatus, StaffMember, StaffPage,
  TokenResponse, UpdateBusinessRequest,
} from './types';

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
};
