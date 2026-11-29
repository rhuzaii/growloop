import { request, requestWithMeta } from './http';
import type {
  AchievementPage, BadgeRequest, Challenge, ChallengePage, ChallengeRequest, EngagementBadge, EngagementSettings, EngagementSummary, Mission,
  MissionPage, MissionRequest, MissionStatus, ParticipantPage, SettingsRequest, StreakPage,
} from './types';
import type {
  BusinessRedemption, BusinessRedemptionPage, RedeemResponse, RedemptionStatus, Reward, RewardPage, RewardRequest, RewardStatus, RewardVersion,
  VerifyResponse,
} from './types';
import type {
  ActivationCode, BusinessCustomer, CustomerLoyaltyAccount, EntryType, LedgerEntry, LedgerPage, LoyaltyAccountPage, LoyaltyProgram,
  LoyaltyProgramDetail, LoyaltySummary, PreviewResponse, ProgramRequest, BusinessCustomerPage, BusinessProfile, CancelPurchaseRequest, CreatePurchaseRequest, JoinLink,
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

  // Phase 4 — loyalty (contracts/loyalty). Award maths stays on the server (preview endpoint).
  loyaltyPrograms: () => request<LoyaltyProgram[]>('/api/v1/loyalty/programs'),
  loyaltyProgram: (programId: string) => request<LoyaltyProgramDetail>(`/api/v1/loyalty/programs/${encodeURIComponent(programId)}`),
  createProgram: (body: ProgramRequest) => request<LoyaltyProgramDetail>('/api/v1/loyalty/programs', { method: 'POST', body }),
  updateProgram: (programId: string, etag: string, body: ProgramRequest) =>
    request<LoyaltyProgramDetail>(`/api/v1/loyalty/programs/${encodeURIComponent(programId)}`, { method: 'PUT', body, headers: { 'If-Match': etag } }),
  activateProgram: (programId: string) =>
    request<LoyaltyProgramDetail>(`/api/v1/loyalty/programs/${encodeURIComponent(programId)}/activate`, { method: 'POST' }),
  deactivateProgram: (programId: string) =>
    request<LoyaltyProgramDetail>(`/api/v1/loyalty/programs/${encodeURIComponent(programId)}/deactivate`, { method: 'POST' }),
  deleteProgram: (programId: string) => request<undefined>(`/api/v1/loyalty/programs/${encodeURIComponent(programId)}`, { method: 'DELETE' }),
  previewProgram: (body: { type: ProgramRequest['type']; earningRule: ProgramRequest['earningRule']; amounts: string[] }) =>
    request<PreviewResponse>('/api/v1/loyalty/programs/preview', { method: 'POST', body }),
  loyaltySummary: () => request<LoyaltySummary>('/api/v1/loyalty/summary'),
  loyaltyAccounts: (params: { page?: number; size?: number; sort?: string }) =>
    request<LoyaltyAccountPage>(`/api/v1/loyalty/accounts${query(params)}`),
  loyaltyAccount: (customerId: string) => request<CustomerLoyaltyAccount>(`/api/v1/loyalty/accounts/${encodeURIComponent(customerId)}`),
  loyaltyLedger: (params: { customerId?: string | undefined; entryType?: EntryType | undefined; from?: string | undefined; to?: string | undefined;
    page?: number; size?: number }) =>
    request<LedgerPage>(`/api/v1/loyalty/ledger${query(params)}`),
  adjustLoyalty: (idempotencyKey: string, body: { customerId: string; delta: number; reason: string }) =>
    request<LedgerEntry>('/api/v1/loyalty/adjustments', { method: 'POST', body, headers: { 'Idempotency-Key': idempotencyKey } }),

  // Phase 5 — rewards and redemption (contracts/rewards). Eligibility and limits are decided only by the server.
  rewards: (params: { status?: RewardStatus | undefined; q?: string | undefined; page?: number; size?: number }) =>
    request<RewardPage>(`/api/v1/rewards${query(params)}`),
  reward: (rewardId: string) => request<Reward>(`/api/v1/rewards/${encodeURIComponent(rewardId)}`),
  createReward: (body: RewardRequest) => request<Reward>('/api/v1/rewards', { method: 'POST', body }),
  updateReward: (rewardId: string, etag: string, body: RewardRequest) =>
    request<Reward>(`/api/v1/rewards/${encodeURIComponent(rewardId)}`, { method: 'PUT', body, headers: { 'If-Match': etag } }),
  rewardAction: (rewardId: string, action: 'activate' | 'deactivate' | 'archive') =>
    request<Reward>(`/api/v1/rewards/${encodeURIComponent(rewardId)}/${action}`, { method: 'POST' }),
  rewardVersions: (rewardId: string) => request<RewardVersion[]>(`/api/v1/rewards/${encodeURIComponent(rewardId)}/versions`),
  redemptions: (params: { status?: RedemptionStatus | undefined; rewardId?: string | undefined; customerId?: string | undefined;
    from?: string | undefined; to?: string | undefined; page?: number; size?: number }) =>
    request<BusinessRedemptionPage>(`/api/v1/rewards/redemptions${query(params)}`),
  redemption: (redemptionId: string) => request<BusinessRedemption>(`/api/v1/rewards/redemptions/${encodeURIComponent(redemptionId)}`),
  verifyCode: (code: string) => request<VerifyResponse>('/api/v1/rewards/redemptions/verify', { method: 'POST', body: { code } }),
  /** 200 REDEEMED, or 202 REDEEMING while the loyalty debit is still being completed (ADR-008). */
  redeem: (idempotencyKey: string, redemptionId: string, verificationToken: string) =>
    requestWithMeta<RedeemResponse>(`/api/v1/rewards/redemptions/${encodeURIComponent(redemptionId)}/redeem`, {
      method: 'POST', body: { verificationToken }, headers: { 'Idempotency-Key': idempotencyKey } }),

  // Phase 6 — engagement (contracts/engagement). Progress, streaks and badges are computed only by the server.
  engagementSettings: () => requestWithMeta<EngagementSettings>('/api/v1/engagement/settings'),
  updateEngagementSettings: (etag: string, body: SettingsRequest) =>
    request<EngagementSettings>('/api/v1/engagement/settings', { method: 'PUT', body, headers: { 'If-Match': etag } }),
  engagementSummary: () => request<EngagementSummary>('/api/v1/engagement/summary'),
  missions: (params: { status?: MissionStatus | undefined; page?: number; size?: number }) =>
    request<MissionPage>(`/api/v1/engagement/missions${query(params)}`),
  mission: (missionId: string) => request<Mission>(`/api/v1/engagement/missions/${encodeURIComponent(missionId)}`),
  createMission: (body: MissionRequest) => request<Mission>('/api/v1/engagement/missions', { method: 'POST', body }),
  updateMission: (missionId: string, etag: string, body: MissionRequest) =>
    request<Mission>(`/api/v1/engagement/missions/${encodeURIComponent(missionId)}`, { method: 'PUT', body, headers: { 'If-Match': etag } }),
  missionAction: (missionId: string, action: 'activate' | 'pause' | 'end' | 'archive') =>
    request<Mission>(`/api/v1/engagement/missions/${encodeURIComponent(missionId)}/${action}`, { method: 'POST' }),
  missionParticipants: (missionId: string, page = 0) =>
    request<ParticipantPage>(`/api/v1/engagement/missions/${encodeURIComponent(missionId)}/participants${query({ page, size: 20 })}`),
  challenges: () => request<ChallengePage>('/api/v1/engagement/challenges?size=100'),
  createChallenge: (body: ChallengeRequest) => request<Challenge>('/api/v1/engagement/challenges', { method: 'POST', body }),
  challengeAction: (challengeId: string, action: 'activate' | 'end' | 'archive') =>
    request<Challenge>(`/api/v1/engagement/challenges/${encodeURIComponent(challengeId)}/${action}`, { method: 'POST' }),
  challengeParticipants: (challengeId: string) =>
    request<ParticipantPage>(`/api/v1/engagement/challenges/${encodeURIComponent(challengeId)}/participants?size=50`),
  engagementBadges: () => request<EngagementBadge[]>('/api/v1/engagement/badges'),
  createBadge: (body: BadgeRequest) => request<EngagementBadge>('/api/v1/engagement/badges', { method: 'POST', body }),
  badgeAction: (badgeId: string, action: 'activate' | 'deactivate') =>
    request<EngagementBadge>(`/api/v1/engagement/badges/${encodeURIComponent(badgeId)}/${action}`, { method: 'POST' }),
  badgeUnlocks: (badgeId: string) => request<AchievementPage>(`/api/v1/engagement/badges/${encodeURIComponent(badgeId)}/unlocks?size=50`),
  streaks: (page = 0) => request<StreakPage>(`/api/v1/engagement/streaks${query({ page, size: 20 })}`),
};
