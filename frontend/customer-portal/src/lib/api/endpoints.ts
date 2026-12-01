import { request, requestWithMeta } from './http';
import type {
  AchievementPage, MyBadge, MyChallenge, MyEngagement, MyMission, MyStreak,
} from './types';
import type {
  CustomerRewardPage, CustomerReward, IssuedRedemption, NotificationPage, PendingRedemption, Redemption, RedemptionPage, RedemptionStatus,
  UnlockPage, UnlockStatus,
} from './types';
import type {
  CustomerProfile, CustomerPurchasePage, ErasureRequest, MyLedgerPage, MyLoyalty, PublicProgram, CustomerRegistration, OtpRequestResponse, Preferences, PublicBusiness, RegisterCustomerRequest, TokenResponse,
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
  /** Account deletion (ADR-012): needs a recent sign-in (403 REAUTHENTICATION_REQUIRED is handled by the API client). */
  requestErasure: () =>
    request<ErasureRequest>('/api/v1/customers/me/erasure-requests', { method: 'POST', body: { confirm: true } }),
  erasureRequest: (erasureRequestId: string) =>
    request<ErasureRequest>(`/api/v1/customers/me/erasure-requests/${encodeURIComponent(erasureRequestId)}`),
  /** The caller's own purchases at one café (contracts/purchase). businessId is a selection the server re-checks. */
  myPurchases: (businessId: string, page = 0) =>
    request<CustomerPurchasePage>(`/api/v1/customers/me/purchases?businessId=${encodeURIComponent(businessId)}&page=${page}&size=20`),
  /** The caller's own loyalty at one café (contracts/loyalty); progress is computed by the server. */
  myLoyalty: (businessId: string) => request<MyLoyalty>(`/api/v1/loyalty/me?businessId=${encodeURIComponent(businessId)}`),
  myLoyaltyHistory: (businessId: string, page = 0, size = 20) =>
    request<MyLedgerPage>(`/api/v1/loyalty/me/transactions?businessId=${encodeURIComponent(businessId)}&page=${page}&size=${size}`),
  activeProgram: (businessId: string) => request<PublicProgram>(`/api/v1/loyalty/programs/active?businessId=${encodeURIComponent(businessId)}`),

  // Phase 5 — rewards (contracts/rewards). Eligibility shown here is a hint; the server decides every request.
  rewards: (businessId: string) => request<CustomerRewardPage>(`/api/v1/rewards?businessId=${encodeURIComponent(businessId)}&size=100`),
  reward: (rewardId: string) => request<CustomerReward>(`/api/v1/rewards/${encodeURIComponent(rewardId)}`),
  myUnlocks: (businessId: string, status?: UnlockStatus) =>
    request<UnlockPage>(`/api/v1/rewards/me/unlocks?businessId=${encodeURIComponent(businessId)}${status ? `&status=${status}` : ''}&size=50`),
  myRedemptions: (businessId: string, status?: RedemptionStatus) =>
    request<RedemptionPage>(`/api/v1/rewards/me/redemptions?businessId=${encodeURIComponent(businessId)}${status ? `&status=${status}` : ''}&size=50`),
  myRedemption: (redemptionId: string) => request<Redemption>(`/api/v1/rewards/me/redemptions/${encodeURIComponent(redemptionId)}`),
  /** 201 with the one-time code, or 202 RESERVING while Loyalty confirms the hold (ADR-008). */
  requestRedemption: (idempotencyKey: string, rewardId: string) =>
    requestWithMeta<IssuedRedemption | PendingRedemption>(`/api/v1/rewards/${encodeURIComponent(rewardId)}/redemptions`, {
      method: 'POST', headers: { 'Idempotency-Key': idempotencyKey } }),
  newCode: (redemptionId: string) =>
    request<IssuedRedemption>(`/api/v1/rewards/me/redemptions/${encodeURIComponent(redemptionId)}/code`, { method: 'POST' }),
  cancelRedemption: (redemptionId: string) =>
    request<Redemption>(`/api/v1/rewards/me/redemptions/${encodeURIComponent(redemptionId)}/cancel`, { method: 'POST' }),
  notifications: (unreadOnly = false) => request<NotificationPage>(`/api/v1/rewards/me/notifications?unreadOnly=${unreadOnly}&size=50`),
  readNotification: (notificationId: string) =>
    request<undefined>(`/api/v1/rewards/me/notifications/${encodeURIComponent(notificationId)}/read`, { method: 'POST' }),
  readAllNotifications: () => request<undefined>('/api/v1/rewards/me/notifications/read-all', { method: 'POST' }),

  // Phase 6 — engagement (contracts/engagement). Read-only except joining; progress is never sent from here.
  myEngagement: (businessId: string) => request<MyEngagement>(`/api/v1/engagement/me?businessId=${encodeURIComponent(businessId)}`),
  myMissions: (businessId: string, view?: 'AVAILABLE' | 'COMPLETED') =>
    request<MyMission[]>(`/api/v1/engagement/me/missions?businessId=${encodeURIComponent(businessId)}${view ? `&view=${view}` : ''}`),
  myMission: (missionId: string) => request<MyMission>(`/api/v1/engagement/me/missions/${encodeURIComponent(missionId)}`),
  joinMission: (missionId: string) => request<MyMission>(`/api/v1/engagement/me/missions/${encodeURIComponent(missionId)}/join`, { method: 'POST' }),
  myChallenges: (businessId: string) => request<MyChallenge[]>(`/api/v1/engagement/me/challenges?businessId=${encodeURIComponent(businessId)}`),
  joinChallenge: (challengeId: string) =>
    request<MyChallenge>(`/api/v1/engagement/me/challenges/${encodeURIComponent(challengeId)}/join`, { method: 'POST' }),
  myStreak: (businessId: string) => request<MyStreak>(`/api/v1/engagement/me/streak?businessId=${encodeURIComponent(businessId)}`),
  myBadges: (businessId: string) => request<MyBadge[]>(`/api/v1/engagement/me/badges?businessId=${encodeURIComponent(businessId)}`),
  myAchievements: (businessId: string) =>
    request<AchievementPage>(`/api/v1/engagement/me/achievements?businessId=${encodeURIComponent(businessId)}&size=50`),
};

/** Version of the customer terms shown in this portal (must match Customer Service's CUSTOMER_TERMS_VERSION). */
export const TERMS_VERSION = '2026-11';
