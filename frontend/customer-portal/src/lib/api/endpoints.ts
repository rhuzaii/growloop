import { request } from './http';
import type {
  CustomerProfile, CustomerPurchasePage, MyLedgerPage, MyLoyalty, PublicProgram, CustomerRegistration, OtpRequestResponse, Preferences, PublicBusiness, RegisterCustomerRequest, TokenResponse,
} from './types';

/** One function per contract operation used by this portal. The mobile number is never sent to Customer Service. */
export const api = {
  publicBusiness: (slug: string) => request<PublicBusiness>(`/api/v1/businesses/public/${encodeURIComponent(slug)}`, { auth: false }),
  requestOtp: (mobileNumber: string) =>
    request<OtpRequestResponse>('/api/v1/auth/customer/otp/request', { method: 'POST', body: { mobileNumber }, auth: false }),
  verifyOtp: (body: { otpRequestId: string; mobileNumber: string; otp: string }) =>
    request<TokenResponse>('/api/v1/auth/customer/otp/verify', { method: 'POST', body, auth: false }),
  me: () => request<CustomerProfile>('/api/v1/customers/me'),
  register: (body: RegisterCustomerRequest) => request<CustomerRegistration>('/api/v1/customers/register', { method: 'POST', body }),
  updateProfile: (body: { fullName?: string; email?: string | null; dateOfBirth?: string | null }) =>
    request<CustomerProfile>('/api/v1/customers/me', { method: 'PATCH', body }),
  preferences: () => request<Preferences>('/api/v1/customers/me/preferences'),
  updatePreferences: (marketingConsent: boolean) =>
    request<Preferences>('/api/v1/customers/me/preferences', { method: 'PUT', body: { marketingConsent } }),
  /** The caller's own purchases at one café (contracts/purchase). businessId is a selection the server re-checks. */
  myPurchases: (businessId: string, page = 0) =>
    request<CustomerPurchasePage>(`/api/v1/customers/me/purchases?businessId=${encodeURIComponent(businessId)}&page=${page}&size=20`),
  /** The caller's own loyalty at one café (contracts/loyalty); progress is computed by the server. */
  myLoyalty: (businessId: string) => request<MyLoyalty>(`/api/v1/loyalty/me?businessId=${encodeURIComponent(businessId)}`),
  myLoyaltyHistory: (businessId: string, page = 0, size = 20) =>
    request<MyLedgerPage>(`/api/v1/loyalty/me/transactions?businessId=${encodeURIComponent(businessId)}&page=${page}&size=${size}`),
  activeProgram: (businessId: string) => request<PublicProgram>(`/api/v1/loyalty/programs/active?businessId=${encodeURIComponent(businessId)}`),
};

/** Version of the customer terms shown in this portal (must match Customer Service's CUSTOMER_TERMS_VERSION). */
export const TERMS_VERSION = '2026-11';
